package qing.albatross.demo;

import java.util.ArrayList;
import java.util.List;

import qing.albatross.nativehook.AlbNative;
import qing.albatross.nativehook.HookRecord;
import qing.albatross.nativehook.Stalker;
import qing.albatross.nativehook.StalkerConfig;
import qing.albatross.nativehook.StalkerEvent;
import qing.albatross.nativehook.StalkerFollowHandle;

/**
 * stalker 与 hookInstruction 组合验证(回调内发起 follow 的延迟语义):
 * 场景 1 hookInstruction 回调内 follow/unfollow: onEnter 里 followCurrentThread、
 *   onLeave 里 unfollowCurrentThread, 不配置任何 exclude —— follow 延迟到回调
 *   分发之后激活, ART/JNI 分发路径(libart.so 与 JIT 代码缓存)不进 trace,
 *   追踪窗口精确等于本次调用, 多轮独立(每轮 3 次 inner 调用);
 * 场景 2 followFunction 与同函数 hookInstruction 并存: Java 回调分发发生在
 *   追踪状态下由边界自动暂停/恢复, 不崩溃;
 * 场景 3 裸 follow(排除 jit 缓存)穿过被 hook 函数: 回调在排除区原生窗口内
 *   分发, 与既有裸 follow 语义一致。
 */
public class StalkerHookTraceTest {

  static volatile int eventCount;
  static volatile int innerCalls;
  static volatile int enterCount;
  static volatile int leaveCount;
  static volatile int transformedBlocks;
  static final List<Long> eventLocations = new ArrayList<>();
  static final List<Integer> eventTypes = new ArrayList<>();

  static void check(boolean cond, String message) {
    if (!cond)
      throw new AssertionError(message);
  }

  static void resetStats() {
    eventCount = 0;
    innerCalls = 0;
    enterCount = 0;
    leaveCount = 0;
    transformedBlocks = 0;
    synchronized (eventLocations) {
      eventLocations.clear();
      eventTypes.clear();
    }
  }

  static void drainEvents() throws Exception {
    Stalker.flushEvents();
    Thread.sleep(500);
  }

  /** 事件相关地址(CALL 的 target 与其余事件的 location)全部记下来用于模块归属检查。 */
  static void noteEvents(List<StalkerEvent> events, long inner) {
    eventCount += events.size();
    synchronized (eventLocations) {
      for (StalkerEvent event : events) {
        eventLocations.add(event.location);
        eventTypes.add(event.type == null ? -1 : event.type.ordinal());
        if (event.type == StalkerEvent.Type.CALL) {
          eventLocations.add(event.target);
          eventTypes.add(event.type.ordinal());
          if (event.target == inner)
            innerCalls++;
        }
      }
    }
  }

  static String typeName(int ordinal) {
    StalkerEvent.Type[] ts = StalkerEvent.Type.values();
    return ordinal >= 0 && ordinal < ts.length ? ts[ordinal].name() : "?" + ordinal;
  }

  /** 在 /proc/self/maps 里找包含 addr 的行（真实归属，不受模块间隙归因误导）。 */
  static String mapsOwner(long addr) {
    try {
      java.io.BufferedReader r = new java.io.BufferedReader(
          new java.io.FileReader("/proc/self/maps"));
      String line;
      while ((line = r.readLine()) != null) {
        int dash = line.indexOf('-');
        int sp = line.indexOf(' ');
        if (dash <= 0 || sp <= dash) continue;
        long lo = Long.parseUnsignedLong(line.substring(0, dash), 16);
        long hi = Long.parseUnsignedLong(line.substring(dash + 1, sp), 16);
        if (addr >= lo && addr < hi)
          return line.trim();
      }
      r.close();
    } catch (Exception ignored) {
    }
    return "<not mapped>";
  }

  /**
   * 断言没有事件落在 ART 区间(libart*.so 等文件映射与 [anon:dalvik-*] 匿名区):
   * 归因按 /proc/self/maps 的**包含映射行**精确判定。不能用模块基址的
   * [base_i, base_{i+1}) 间隙归因 —— 模块之间存在大量匿名可执行映射
   * (框架伪装成 [anon:vdso] 的桩/thunk slice 就在其中), 落在 libart* 模块
   * 后面的间隙里会被误判成 ART 事件(布局相关的假阳性, 2026-10-20 实测
   * 伪装 slice 恰好排在 libartpalette 后面误报过一次)。
   */
  static void checkNoArtEvents() {
    StringBuilder artDump = new StringBuilder();
    int artCount = 0;
    synchronized (eventLocations) {
      for (int e = 0; e < eventLocations.size(); e++) {
        long loc = eventLocations.get(e);
        String line = mapsOwner(loc);
        String[] tok = line.split("\\s+");
        if (tok.length < 2) continue;
        String name = tok.length >= 6 ? tok[tok.length - 1] : "";
        boolean inArt = name.contains("libart") || name.contains("dalvik");
        if (inArt) {
          artCount++;
          if (artDump.length() < 800)
            artDump.append(String.format(" [%d] %s 0x%x %s;", e,
                typeName(eventTypes.get(e)), loc, name));
        }
      }
      check(artCount == 0, "events inside ART region: total=" + eventLocations.size()
          + " artEvents=" + artCount + artDump);
    }
  }

  public static void test() throws Exception {
    TestRunner.run("followInsideHookCallback", StalkerHookTraceTest::testFollowInsideHookCallback);
    TestRunner.run("followFunctionWithJavaHook", StalkerHookTraceTest::testFollowFunctionWithJavaHook);
    TestRunner.run("bareFollowAcrossHookedFunction", StalkerHookTraceTest::testBareFollowAcrossHookedFunction);
  }

  /** 场景 1: onEnter 回调内 follow + onLeave 回调内 unfollow, 无任何 exclude。 */
  static void testFollowInsideHookCallback() throws Exception {
    resetStats();
    long inner = StalkerTest.innerAddress();
    StalkerConfig config = new StalkerConfig().call(true).block(true);
    config.transformer = iterator -> {
      transformedBlocks++;
      while (iterator.next())
        iterator.keep();
    };
    config.eventListener = events -> noteEvents(events, inner);
    // 刻意不配置 exclude: 回调分发由 native 侧边界暂停保护,
    // 旧实现会把 JNI 返回路径(libart/解释器/JIT)整段拉进 trace 甚至崩溃
    HookRecord record = AlbNative.hookInstruction("api",
        "Java_qing_albatross_demo_StalkerTest_targetFunction",
        (invokeContext, userdata) -> {
          enterCount++;
          Stalker.followCurrentThread(config);
        },
        (invokeContext, userdata) -> {
          leaveCount++;
          Stalker.unfollowCurrentThread();
        },
        null);
    check(record != null, "hookInstruction failed");
    try {
      check(StalkerTest.targetFunction(1) == StalkerTest.expected(1), "round 1 result");
      check(StalkerTest.targetFunction(2) == StalkerTest.expected(2), "round 2 result");
      check(StalkerTest.targetFunction(3) == StalkerTest.expected(3), "round 3 result");
    } finally {
      record.unHook();
    }
    drainEvents();
    check(eventCount > 0, "no events delivered");
    check(transformedBlocks > 0, "transformer never invoked: " + transformedBlocks);
    // target(n) = mid(n)+inner(n+1)-inner(n-1), mid 又调 inner(n): 每轮 3 次
    check(innerCalls == 9, "inner call count " + innerCalls + ", expected 9 (3 per round)");
    checkNoArtEvents();
    // unhook 后行为恢复
    check(StalkerTest.targetFunction(4) == StalkerTest.expected(4), "unhook did not restore");
  }

  /** 场景 2: followFunction 先挂(hook 先 follow), Java onEnter 分发处于追踪状态。 */
  static void testFollowFunctionWithJavaHook() throws Exception {
    resetStats();
    long inner = StalkerTest.innerAddress();
    StalkerConfig config = new StalkerConfig().call(true);
    config.eventListener = events -> noteEvents(events, inner);
    StalkerFollowHandle handle = Stalker.followFunction(StalkerTest.targetAddress(), config);
    check(handle != null, "followFunction returned null");
    HookRecord record = AlbNative.hookInstruction("api",
        "Java_qing_albatross_demo_StalkerTest_targetFunction",
        (invokeContext, userdata) -> enterCount++,
        (invokeContext, userdata) -> leaveCount++,
        null);
    check(record != null, "hookInstruction failed");
    try {
      check(StalkerTest.targetFunction(5) == StalkerTest.expected(5), "result");
    } finally {
      record.unHook();
      handle.unhook();
    }
    drainEvents();
    check(enterCount == 1 && leaveCount == 1,
        "hook callbacks " + enterCount + "/" + leaveCount + ", expected 1/1");
    check(innerCalls >= 3, "inner calls under followFunction: " + innerCalls);
    check(eventCount > 0, "no events");
  }

  /** 场景 3: 裸 follow(排除 jit 缓存)期间调用被 hook 函数, 回调在排除区原生窗口分发。 */
  static void testBareFollowAcrossHookedFunction() throws Exception {
    resetStats();
    long inner = StalkerTest.innerAddress();
    Stalker.excludeNamed("jit-code-cache");
    StalkerConfig config = new StalkerConfig().call(true);
    config.eventListener = events -> noteEvents(events, inner);
    HookRecord record = AlbNative.hookInstruction("api",
        "Java_qing_albatross_demo_StalkerTest_targetFunction",
        (invokeContext, userdata) -> enterCount++,
        (invokeContext, userdata) -> leaveCount++,
        null);
    check(record != null, "hookInstruction failed");
    try {
      Stalker.followCurrentThread(config);
      int result;
      try {
        result = StalkerTest.targetFunction(5);
      } finally {
        Stalker.unfollowCurrentThread();
      }
      check(result == StalkerTest.expected(5), "result during bare follow");
    } finally {
      record.unHook();
      // 排除表是会话级配置, 清理避免影响后续用例
      Stalker.clearExclusions();
    }
    drainEvents();
    check(enterCount == 1 && leaveCount == 1,
        "hook callbacks in excluded window: " + enterCount + "/" + leaveCount);
    check(eventCount > 0, "no events during bare follow");
  }
}
