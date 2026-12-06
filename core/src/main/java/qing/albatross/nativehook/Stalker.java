/*
 * Copyright 2025 QingWan (qingwanmail@foxmail.com)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package qing.albatross.nativehook;

import java.util.List;

import qing.albatross.core.Albatross;

/**
 * 代码追踪(stalker)入口: 把 native stalker 引擎暴露给 Java,
 * 可收集 call/ret/exec/block/compile 事件流, 并通过 {@link StalkerTransformer}
 * 与 {@link StalkerCallout} 在 Java 里编写指令级追踪逻辑。
 *
 * <p>推荐使用 {@link #followFunction(long, StalkerConfig)}: 只在目标函数
 * 调用树内追踪, 进入前/返回后的 Java 线程 ART 代码完全不被追踪;
 * 目标函数退出时自动 unfollow, 递归/嵌套调用按深度计数处理。
 * 需要 Java 回调里按条件控制追踪窗口时, 可用
 * {@code AlbNative.hookInstruction} 的 onEnter 里 {@link #followCurrentThread}、
 * onLeave 里 {@link #unfollowCurrentThread} 组合出等价语义(见其 javadoc)。
 *
 * <p>约束:
 * <ul>
 *   <li>整进程同时只有一个 stalker 会话, 后配置者生效; 多线程并发
 *       followFunction 的目标函数时共享同一深度计数(v1 假设单线程调用)。</li>
 *   <li>事件在专用投递线程上批量回调({@link StalkerEventListener}), 追踪线程
 *       本身绝不回调 Java, 因此事件回调里可安全做任何事。</li>
 *   <li>{@link StalkerIterator#putCallout} 在 arm32 上暂不支持。</li>
 * </ul>
 */
public final class Stalker {

  private static volatile StalkerEventListener currentListener;
  private static Thread deliveryThread;

  static {
    /* 线程名留空（默认 Thread-N）：反检测（FLAG_ANTI_DETECTION）不管线程名，目标 app 用
     * Thread.getAllThreads()/getAllStackTraces() 或读 /proc/self/task/<tid>/comm 就能看见，
     * 带框架字样的名字等于自报家门。也**不要**伪装成系统线程名（同名重复本身是异常）。
     * 框架其它线程（注入 worker、内联防护 worker）同样不设名字。 */
    deliveryThread = new Thread(Stalker::deliverLoop);
    deliveryThread.setDaemon(true);
    deliveryThread.start();
  }

  private Stalker() {
  }

  /**
   * 按函数追踪(推荐入口): hook 目标函数地址, 进入时开始追踪、退出时自动结束。
   * 只有目标函数调用树内的代码被追踪, 之后的每次调用都会自动开关追踪。
   *
   * @param address 目标函数地址(可通过 DlInfo 查符号获得)
   * @return 句柄, unhook 撤销; 不要在目标函数执行中 unhook
   */
  public static StalkerFollowHandle followFunction(long address, StalkerConfig config) {
    if (address == 0)
      return null;
    applyConfig(config);
    long handle = AlbNative.stalkerFollowFunction(address, config.eventMask(),
        config.eventBatchSize, config.transformer);
    if (handle == 0)
      return null;
    return new StalkerFollowHandle(handle);
  }

  /** 按函数追踪的符号便捷方法: 在指定 so 中按符号查地址后 followFunction。 */
  public static StalkerFollowHandle followSymbol(String libName, String symbol, StalkerConfig config) {
    DlInfo dlInfo = AlbNative.openLib(libName);
    if (dlInfo == null)
      return null;
    long address = dlInfo.getSymbolAddress(symbol);
    dlInfo.close();
    if (address == 0)
      return null;
    return followFunction(address, config);
  }

  /**
   * 追踪当前线程的全部后续执行。会连带追踪 Java 线程上的 ART 代码, 建议先 excludeModule。
   *
   * <p>在 {@code AlbNative.hookInstruction} 的 onEnter/onLeave 回调内调用时自动延迟:
   * 实际 follow 推迟到回调分发返回之后(java_hook_enter/java_hook_leave 边界)执行,
   * 追踪从拦截器跳板直达目标函数——ART/JNI 分发路径(libart.so 与 JIT 代码缓存)
   * 在激活前已原生执行完毕, 不会出现在 trace 里, 因此<b>无需</b> excludeNamed
   * ("jit-code-cache")。推荐模式: onEnter 里 follow + onLeave 里
   * {@link #unfollowCurrentThread} = 精确追踪本次调用(等价 followFunction);
   * 不 unfollow 则跟随返回路径继续(返回 Java/JIT 仍需 exclude, 沿用裸 follow 约定)。
   * 嵌套回调里的请求在最外层边界生效。
   */
  public static void followCurrentThread(StalkerConfig config) {
    applyConfig(config);
    AlbNative.stalkerFollowMe(config.eventMask(), config.eventBatchSize, config.transformer);
  }

  /**
   * 结束当前线程的追踪。在 hookInstruction 回调内调用时同样延迟到回调边界生效;
   * 若目标函数返回路径上有 onLeave 回调, 追踪会在其分发前暂停, 不会翻译 Java 代码。
   */
  public static void unfollowCurrentThread() {
    AlbNative.stalkerUnfollowMe();
  }

  /**
   * 追踪其他线程(ptrace 感染方式, 仅限同进程线程)。
   *
   * <p>arm64 / x86_64 / x86 后端均可用; i386 后端跨线程 follow 的事件投递仍有
   * 既有缺口(demo 用例在该架构上跳过)。失败(线程不存在 / 已在追踪 / ptrace 被拒)
   * 时本方法静默返回; 需要区分成功与否用
   * {@link #tryFollowThread(long, StalkerConfig)}。
   *
   * <p>本方法走旧 JNI 路径(先 {@link #setTimeout} 开新窗口、再校验 tid), 所以
   * <b>即使 follow 失败也已经清掉了上一轮的停止状态</b>; 需要"失败不复活已停窗口"
   * 的语义请用 {@link #tryFollowThread(long, StalkerConfig)}。
   */
  public static void followThread(long threadId, StalkerConfig config) {
    /* 保持旧 JNI 入口: release/jniLibs 是独立发布的资产, 旧库没有
     * stalkerTryFollowThread; 走旧方法可继续兼容旧库(失败仍静默)。 */
    applyConfig(config);
    AlbNative.stalkerFollowThread(threadId, config.eventMask(), config.eventBatchSize,
        config.transformer);
  }

  /**
   * 追踪其他线程并返回是否成功(失败原因对应 native 的 ALB_STALKER_FOLLOW_*)。
   *
   * <p>与 {@link #followThread(long, StalkerConfig)} 的关键区别在窗口语义:
   * <b>失败不会清停止状态</b>——tid 不存在(ERR_THREAD)、已在追踪(ERR_BUSY)、
   * 参数非法(ERR_ARG)时 {@link #getStopReason()} 保持原值, 上一轮因超时/事件数
   * 上限停掉的窗口不会被这次失败调用"复活"。<b>成功</b>时按 config 的
   * {@link StalkerConfig#timeoutMs} / {@link StalkerConfig#maxEvents} 开新窗口
   * (native follow() 清停止状态, 首个 exec ctx 创建时按新配置起算)。
   *
   * <p>需要配套的新版 native 库(旧版 release so 既没有该 JNI 方法、也没有
   * 配置用的 stalkerConfigureWindow, 调用会 UnsatisfiedLinkError; 两边是同一批
   * 新增入口, 没有额外的版本兼容负担)。同一线程不要同时用 followThread 与
   * {@link #followFunction}(每线程一个 exec ctx); unfollowThread 是协作式的:
   * 目标线程在下一个块边界才退出插桩。
   */
  public static boolean tryFollowThread(long threadId, StalkerConfig config) {
    if (threadId <= 0)
      return false;
    /* 配置阶段只写窗口参数(不清停止状态): 下面的 follow 可能因 tid 不存在/
     * 重复 follow 失败, 已停的窗口必须保持停止(getStopReason() 不变)。
     * 成功时 native follow() 自己清停止状态, create_exec_ctx() 按这份配置开窗。 */
    applyWindowConfig(config);
    applyListener(config);
    return AlbNative.stalkerTryFollowThread(threadId, config.eventMask(),
        config.eventBatchSize, config.transformer) == 0;
  }

  /** 结束指定线程的追踪(协作式: 目标在下一个块边界退出插桩)。 */
  public static void unfollowThread(long threadId) {
    AlbNative.stalkerUnfollowThread(threadId);
  }

  /**
   * 排除内存区间: 区间内的代码原生执行、不产生事件。
   * 注意: 追踪链在排除区断裂——从排除区内跳出的调用(含 JNI 返回后再调用的
   * native 函数)不再被追踪, 除非追踪点(如 followFunction 的 hook)重新拉回。
   */
  public static void exclude(long start, long size) {
    AlbNative.stalkerExcludeRange(start, size);
  }

  /** 排除整个模块的可执行段, 如 "libart.so"(断链语义见 {@link #exclude})。 */
  public static void excludeModule(String moduleName) {
    AlbNative.stalkerExcludeModule(moduleName);
  }

  /**
   * 按子串排除可执行区间, 同时匹配文件路径与匿名区间名,
   * 如 "jit-code-cache"(匹配 [anon:dalvik-jit-code-cache])。
   * 追踪 Java 线程时应排除 JIT 代码缓存: 其内容会被 ART 持续失效与回收,
   * 重写执行必然崩溃(断链语义见 {@link #exclude})。
   */
  public static void excludeNamed(String nameSubstring) {
    AlbNative.stalkerExcludeNamed(nameSubstring);
  }

  /**
   * 圈定追踪内存区间: 与 {@link #exclude} 对偶的白名单。未配置任何 include
   * 范围时不生效(全追踪); 一旦配置, 集合外的调用目标原生执行真实函数、
   * 返回后继续追踪(与排除区同机制), 以此把翻译范围收敛到集合内。
   * 注意与 exclude 相同的边界: 过滤只发生在调用目标判定, 跳转与返回的
   * 续块不经判定仍会被翻译——从 so 外发起 follow 时入口块会追踪一小段,
   * 要严格从 so 内开始应配合 followSymbol/followFunction 指定集合内入口。
   * 多次调用为并集; exclude 永远优先, 可用 {@link #exclude} 在 include
   * 集合内挖洞。范围在调用时快照, 应在 follow 之前配置; arm32 不支持。
   */
  public static void include(long start, long size) {
    AlbNative.stalkerIncludeRange(start, size);
  }

  /**
   * 圈定整个模块的可执行段, 如 "libfoo.so"(路径子串匹配, "foo" 亦可)。
   * 只有执行位于该模块内才被追踪; 组合语义见 {@link #include}。
   */
  public static void includeModule(String moduleName) {
    AlbNative.stalkerIncludeModule(moduleName);
  }

  /** 清空 include 白名单, 恢复全追踪(不影响 exclude 配置)。 */
  public static void clearInclusions() {
    AlbNative.stalkerClearInclusions();
  }

  /** 清空 exclude 排除列表(不影响 include 配置)。 */
  public static void clearExclusions() {
    AlbNative.stalkerClearExclusions();
  }

  /**
   * 代码已变更时使对应块的缓存失效, 重新编译。
   *
   * <p>线程语义: 调用线程自己正被追踪时只作用于该线程; 其它线程(未被追踪的
   * 控制器线程/主线程)调用时对所有被追踪线程生效 —— 可以在控制器线程上安全
   * 调用, 用来响应"目标代码被改写"。
   */
  public static void invalidate(long address) {
    AlbNative.stalkerInvalidate(address);
  }

  /** 回收不再被引用的生成代码块。 */
  public static boolean garbageCollect() {
    return AlbNative.stalkerGarbageCollect();
  }

  /**
   * 信任阈值: 块被复用多少次后保留原始代码快照以检测自修改代码。
   * 0 表示不检测, 越大越快但自修改代码可能出错, 默认 1。
   */
  public static void setTrustThreshold(int threshold) {
    AlbNative.stalkerSetTrustThreshold(threshold);
  }

  /** 暂停当前线程的追踪(与 deactivate 前的 activate 点衔接)。 */
  public static void deactivate() {
    AlbNative.stalkerDeactivate();
  }

  /** 从指定地址恢复当前线程的追踪。 */
  public static void activate(long target) {
    AlbNative.stalkerActivate(target);
  }

  /**
   * 把 native 侧尚未投递的事件立即封批(通常在 unfollow 后调用以取回尾部事件)。
   *
   * <p>只封批、不等待投递: 事件由专用投递线程(≥2ms 轮询)异步取走, 返回时该批可能
   * 还没被取走, 紧接着读 listener 攒的列表会偏少甚至为空。要"取齐"请先轮询
   * {@link #getEventCount()} 至连续几百毫秒不再增长(或等事件流尾部的 STOPPED 事件),
   * 再读列表。
   *
   * <p>注意 STOPPED 只在窗口由超时/上限**自动停止**时产生: 手工 unfollow
   * (含 {@link StalkerFollowHandle#unhook()}、{@link #unfollowCurrentThread()})不会
   * 产生它, 那种情况只能按轮询 {@link #getEventCount()} 至稳定的方式取尾部事件。
   */
  public static void flushEvents() {
    AlbNative.stalkerFlushEvents();
  }

  /**
   * 追踪窗口时长(毫秒): 到点自动停止所有追踪、解除 followFunction 武装, 并向事件流
   * 尾部投递一条 {@link StalkerEvent.Type#STOPPED}(原因 {@link StalkerEvent#REASON_TIMEOUT})。
   * 默认 60000 兜底; 显式 0 = 不限时。
   *
   * <p>本调用同时开启新一轮窗口: 清除上一次的停止状态, 之前被超时解除武装的
   * followFunction 钩子重新可用(不必重新 followFunction)。
   */
  public static void setTimeout(int timeoutMs) {
    AlbNative.stalkerSetTimeout(timeoutMs);
  }

  /**
   * 事件数上限(0 = 不限): 抓够该数量事件后自动停止, 停止原因
   * {@link StalkerEvent#REASON_MAX_EVENTS}。软上限(5ms 轮询), 可能略超。
   *
   * <p>注意: 这是"下一次 follow 之前"的临时设置——follow 时
   * {@link StalkerConfig#maxEvents} 会覆盖它(该字段默认 0 = 不限);
   * 要长期生效请写进 config。
   */
  public static void setMaxEvents(int maxEvents) {
    AlbNative.stalkerSetMaxEvents(maxEvents);
  }

  /** 上次窗口的停止原因: 0 无(用户 unfollow/目标退出) / 1 超时 / 2 事件数上限。 */
  public static int getStopReason() {
    return AlbNative.stalkerGetStopReason();
  }

  /**
   * 本次窗口内引擎已生成(emit)的事件数(窗口开始/重新开窗时清零)。
   *
   * <p>不是"listener 已收到"的事件数: 事件由投递线程异步取走, 返回时可能仍有未投递的
   * 在途批次; 桥侧缓冲分配失败的事件会被丢弃但照常计数。另外超时/上限触发的 STOPPED
   * 标记事件不经计数点, 它出现时列表长度可能比本值大 1。判定"listener 收齐了"请看
   * 事件流尾部的 STOPPED 事件, 或轮询本值至稳定(见 {@link #flushEvents()})。
   *
   * <p>STOPPED 只在窗口由超时/上限**自动停止**时出现; 手工 unfollow(含
   * {@link StalkerFollowHandle#unhook()}、{@link #unfollowCurrentThread()})不产生它,
   * 那种情况请按轮询本值至稳定的方式取尾部事件。
   */
  public static long getEventCount() {
    return AlbNative.stalkerGetEventCount();
  }

  private static void applyConfig(StalkerConfig config) {
    // 追踪窗口: 超时兜底 + 事件数上限(见 StalkerConfig.timeoutMs / maxEvents)
    AlbNative.stalkerSetTimeout(config.timeoutMs);
    AlbNative.stalkerSetMaxEvents(config.maxEvents);
    applyListener(config);
  }

  /**
   * 只写窗口配置(timeoutMs / maxEvents), 不清停止状态、不开新窗口
   * (native 的 {@code stalkerConfigureWindow})。
   *
   * <p>给"先配置、后校验"的入口用: follow 失败(tid 不存在 / 重复 follow)时
   * 已停窗口必须保持停止。成功时由 native follow() 清停止状态、create_exec_ctx()
   * 按这份配置开窗, 所以不需要在这里 arm。
   */
  private static void applyWindowConfig(StalkerConfig config) {
    AlbNative.stalkerConfigureWindow(config.timeoutMs, config.maxEvents);
  }

  /** 事件监听端与投递会话(与窗口配置无关: 任何入口都要更新)。 */
  private static void applyListener(StalkerConfig config) {
    StalkerEventListener listener = config.eventListener;
    currentListener = listener;
    if (listener == null) {
      // 无监听时直接停掉投递循环的消费端, 避免事件积压
      AlbNative.stalkerStopSession();
    }
  }

  private static void deliverLoop() {
    while (true) {
      long[] batch;
      try {
        batch = AlbNative.stalkerPollEvents();
      } catch (UnsatisfiedLinkError | IllegalStateException e) {
        // native 未注册或进程关闭阶段
        sleepQuietly(50);
        continue;
      }
      if (batch == null || batch.length == 0) {
        sleepQuietly(2);
        continue;
      }
      StalkerEventListener listener = currentListener;
      if (listener != null) {
        try {
          List<StalkerEvent> events = StalkerEvent.decode(batch);
          if (!events.isEmpty())
            listener.onEvents(events);
        } catch (Throwable t) {
          Albatross.log("stalker deliver events fail", t);
        }
      }
    }
  }

  private static void sleepQuietly(long millis) {
    try {
      Thread.sleep(millis);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
