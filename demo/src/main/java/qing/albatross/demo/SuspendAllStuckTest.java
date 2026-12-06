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

package qing.albatross.demo;

import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.lang.reflect.Field;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import qing.albatross.annotation.ExecutionOption;
import qing.albatross.annotation.FieldRef;
import qing.albatross.annotation.MethodBackup;
import qing.albatross.annotation.MethodHook;
import qing.albatross.annotation.StaticMethodHook;
import qing.albatross.annotation.StaticMethodHookBackup;
import qing.albatross.annotation.TargetClass;
import qing.albatross.core.Albatross;
import qing.albatross.core.InstructionListener;
import qing.albatross.core.InvocationContext;
import qing.albatross.tracker.EventType;
import qing.albatross.tracker.MethodCallContext;
import qing.albatross.tracker.OceanSinker;
import qing.albatross.tracker.OceanTracker;

import static qing.albatross.annotation.CallWay.CURRENT;
import static qing.albatross.annotation.ExecutionOption.DO_NOTHING;

/**
 * 剩余 SuspendAll 站点的确定性复现矩阵（线上 P1 同族 FATAL）。
 *
 * <p>背景：线上 A13 设备进程在 {@code UiTreePlugin.init → hookClass →
 * Albatross.markHooked} 里被 libart 的
 * {@code UnsafeLogFatalForThreadSuspendAllTimeout} abort（根因是有线程长期持 mutator
 * lock 的 shared 锁，{@code ThreadList::SuspendAll} 拿不到排他锁）。markHooked/
 * markUnhooked 已改成不停世界的 GC-safe 原子写；本用例把<b>其余</b> SuspendAll 站点
 * 逐个在"确实有线程卡住 mutator lock"的条件下触发出来，形成 站点 × 是否 FATAL 的矩阵。
 *
 * <p><b>怎么卡住 mutator lock</b>：{@link #spinMs(int, boolean)} 在 Java 侧声明为
 * {@code @dalvik.annotation.optimization.FastNative}。ART 的 JNI trampoline 对
 * {@code @FastNative} 跳过 {@code artJniMethodStart()} 的
 * {@code TransitionFromRunnableToSuspended(kNative)} —— 线程在整个 native 调用期间
 * 保持 kRunnable（持 mutator lock shared）且不跑 checkpoint。于是任何后续
 * {@code ThreadList::SuspendAll} 都会先等 runnable 线程挂起、再等 mutator lock
 * 排他（各 10s，release ART），最终 abort。普通 native（会 transition 到 kNative、
 * 释放 shared 锁）复现不了现场，<b>不要</b>为了"看起来一样"改回普通 native。
 *
 * <p><b>矩阵怎么跑</b>：
 * <ul>
 *   <li>默认（属性为空 / {@code all}）：按 {@link #CASES} 顺序逐个跑，每个 CASE 打
 *       {@code CASE <name> START/END};</li>
 *   <li>进程被 native abort（FATAL）时没有 END。本类在 START 时把名字写进
 *       {@link #STATE_FILE}，重启后跳过已出现过的 CASE —— 配合
 *       JIT 宿主 的"崩了换进程续跑同一类"，一次调用就能跑完整张表；
 *       要重跑整张表先删掉 state（文件名按运行进程 uid 区分；落点：java 宿主在
 *       {@code /data/local/tmp/}，APK app 在 app cache/）：
 *       {@code adb shell rm -f /data/local/tmp/albatross_suspend_matrix.state.<uid>}
 *       或 {@code adb shell run-as <pkg> rm -f cache/albatross_suspend_matrix.state.<uid>}，
 *       或用属性 {@code debug.albatross.suspendcase=clear} 跑一次；</li>
 *   <li>只跑单个 CASE：{@code adb shell setprop debug.albatross.suspendcase field_bind}，
 *       跑完 {@code setprop debug.albatross.suspendcase ""}。state 文件仍然生效：CASE
 *       崩掉后运行器换进程重跑同一类时会跳过它（否则会以"连续两次拖崩"被 park，
 *       白白多崩一次）。要重跑某个 CASE 先清 state
 *       （{@code setprop debug.albatross.suspendcase clear} 跑一次，或删对应
 *       uid 的 state 文件）。</li>
 * </ul>
 *
 * <p><b>post-fix 语义</b>：必须停世界的站点（instrumentation AddListener/RemoveListener、
 * ocean tracer、JIT clone 槽、事务提交）在"框架自己的长 native 段"计数 &gt; 0 时应当
 * 拒绝/延迟，而不是直接 SuspendAll；纯字段写站点（ensureMethodClassInit/clearSuperClass/
 * setHookerAssignable）不再停世界。为了验证门控，spin 线程会调用框架的
 * {@code alb_stw_diag_hold_long_native()}（弱符号：pre-fix 的 HEAD 没有它，自动退化为
 * "不登记"，矩阵仍是纯 pre-fix 行为）。post-fix 另跑一轮
 * {@code setprop debug.albatross.suspendspin_nogate 1} 关闭登记，验证"门控失效时哪些
 * 站点仍会 FATAL"（残余风险证据）。
 */
public class SuspendAllStuckTest {

  private static final String TAG = "AlbatrossDemo";
  private static final String CASE_ROOT = "qing.albatross.demo.SuspendAllStuckTest";
  private static final String CASE_PROP = "debug.albatross.suspendcase";
  private static final String NOGATE_PROP = "debug.albatross.suspendspin_nogate";
  /**
   * 崩溃续跑状态按**运行进程 uid** 分文件：同设备并发跑 java 宿主套件与 APK
   * 套件时，两个 runner 启动都会清理设备上的续跑记录；共用一份文件时 apk runner
   * 的清理会删掉 java 进程正在用的记录（java 侧矩阵覆盖被切分/重跑）。按 uid
   * 分文件后两边互不触碰。uid 在同一个 runner 的多次进程重启间不变（su→0 /
   * shell→2000 / app→包 uid），"崩了换进程续跑"语义保留。
   *
   * <p>落点分两种（见 {@link #resolveStateFile()}）：APK app 用 app cache
   * （/data/local/tmp 是 0771 shell:shell，app uid 创建文件 EACCES，旧路径在
   * APK 路径实际不生效）；java 宿主没有 Application，退回 /data/local/tmp。
   * 两处文件同名（含 uid），runner 两处都清。
   */
  private static final String STATE_NAME =
      "albatross_suspend_matrix.state." + android.os.Process.myUid()
          + runTagSuffix();
  private static final String STATE_FILE = resolveStateFile();

  /**
   * 同设备并发跑 java-debug/java-release 时，两边是同一 uid、同一 STATE_FILE，
   * 续跑记录会互相污染（一方 append/load 另一方的 CASE）。run_java_tests.sh
   * 通过 ALBATROSS_JAVA_RUN_TAG 传变体名（debug/release），这里只加安全后缀；
   * 未设置时路径与旧行为逐字节一致（APK 路径不带该 env）。
   */
  private static String runTagSuffix() {
    String tag = System.getenv("ALBATROSS_JAVA_RUN_TAG");
    if (tag == null || tag.isEmpty())
      return "";
    StringBuilder sb = new StringBuilder(".");
    for (int i = 0; i < tag.length(); i++) {
      char c = tag.charAt(i);
      if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
          || (c >= '0' && c <= '9') || c == '_' || c == '-')
        sb.append(c);
    }
    return sb.length() == 1 ? "" : sb.toString();
  }

  private static String resolveStateFile() {
    try {
      Class<?> activityThread = Class.forName("android.app.ActivityThread");
      Method currentApplication = activityThread.getDeclaredMethod("currentApplication");
      currentApplication.setAccessible(true);
      Object app = currentApplication.invoke(null);
      if (app != null) {
        Method getCacheDir = app.getClass().getMethod("getCacheDir");
        File cache = (File) getCacheDir.invoke(app);
        if (cache != null && (cache.isDirectory() || cache.mkdirs()))
          return new File(cache, STATE_NAME).getAbsolutePath();
      }
    } catch (Throwable ignore) {
    }
    return "/data/local/tmp/" + STATE_NAME;
  }
  /** 卡住 mutator lock 的时长：release ART 的 SuspendAll 两段等待各 10s，留足余量。 */
  private static final int SPIN_MS = 30000;
  /** 等 spin 线程真正进入 @FastNative（= 已持共享锁）的上限。 */
  private static final long SPIN_ENTER_TIMEOUT_MS = 15000;

  /** CASE 列表（顺序即默认执行顺序）。
   *  ocean_global 放最后：它的停止沿是"disarm + 延迟 30s 拆除"，拆除线程的
   *  RemoveListener（STW）可能落在后续 CASE 的卡锁窗口里、把 FATAL 归因到错误站点。 */
  static final String[] CASES = {
      "hookClass_nonstatic",   // clearSuperClassInSuspend（hook_main.cpp:2005）
      "hookClass_static",      // ensureMethodClassInit（hook_main.cpp:1493）
      "backup_instance",       // doBackup → clearSuperClassInSuspend（2005）
      "backup_static",         // ensureMethodClassInit force=1（1461）
      "assignable",            // setHookerAssignableNative（3119）
      "field_bind",            // art_field.cpp:528（字段表绑定）
      "field_unbind",          // art_field.cpp:603（字段表恢复）
      "ocean_trace",           // ocean_tracer.cpp:1558（AddListener）
      "ocean_sync",            // ocean_tracer.cpp:1566（syncTrace）
      "ocean_stop",            // ocean_tracer.cpp:2077（unHook→RemoveListener）
      "instrumentation_hook",  // instrumentation.cpp:730/763（settleInsState）
      "instrumentation_unhook",// instrumentation.cpp:670/1593（recycleIfIdle/unHook）
      "jit_clone",             // jit.cpp:587 借槽 / 400 registerHeapClone
      "transaction_stw",       // hook_main.cpp:3263（事务提交 code flush）
      "ocean_global",          // ocean_tracer.cpp:1682（traceGlobal AddListener）
  };

  private static final class DeferredException extends RuntimeException {
    DeferredException(String message) {
      super(message);
    }
  }

  /* ------------------------------------------------------------------ */
  /* JNI                                                                 */
  /* ------------------------------------------------------------------ */

  /** @FastNative 是关键：线程保持 kRunnable、持 mutator lock shared、不跑 checkpoint。 */
  @dalvik.annotation.optimization.FastNative
  static native void spinMs(int ms, boolean holdLongNative);

  static native boolean spinActive();

  static native void stopSpin();

  /** 框架"长 native 段"计数是否 > 0（post-fix 才有实现；pre-fix 恒 false）。 */
  static native boolean gateActive();

  /** 当前框架库是否导出长 native 段登记钩子（旧库/陈旧 APK 为 false）。 */
  static native boolean gateSupported();

  private static native String getProp(String key);

  /* ------------------------------------------------------------------ */
  /* 靶子与 hooker                                                       */
  /* ------------------------------------------------------------------ */

  /* hookClass_nonstatic：实例 hook 方法 → 非静态 hooker 分支 */
  static class NonStaticTarget {
    String greet(String name) {
      return "target:" + name;
    }
  }

  static class NonStaticHooker {
    @MethodHook
    private String greet(String name) {
      return "hook:" + greet$Backup(name);
    }

    @MethodBackup
    private native String greet$Backup(String name);
  }

  /* hookClass_static：静态 hook 方法 + 未初始化过的目标类 → ensureMethodClassInit */
  static class UninitStaticTarget {
    static int boot = bootValue();

    private static int bootValue() {
      return 7;
    }

    static int sCalc(int a) {
      return a + 1;
    }
  }

  static class StaticHooker {
    @StaticMethodHook
    static int sCalc(int a) {
      return a + 100;
    }
  }

  /* backup_instance：非静态目标方法 → doBackup → clearSuperClassInSuspend */
  static class BackupInstanceTarget {
    int calc(int a) {
      return a + 1;
    }
  }

  static class BackupInstanceBackup {
    /* 非静态 backup 必须是 private（Albatross.backup 的 Java 侧契约） */
    private native int calc(int a);
  }

  /* backup_static：静态目标方法 + 未初始化过的目标类 → ensureMethodClassInit(force=1) */
  static class UninitBackupTarget {
    static int boot = bootValue();

    private static int bootValue() {
      return 9;
    }

    static int sCalc(int a) {
      return a + 2;
    }
  }

  static class BackupStaticBackup {
    static native int sCalc(int a);
  }

  /* assignable：clearSuperClass 直接路径（非事务） */
  static class AssignableTarget {
    int v = 1;
  }

  static class AssignableHooker extends AssignableTarget {
    int w = 2;
  }

  /* field_bind / field_unbind：art_field 字段表绑定 / 恢复 */
  static class FieldTarget {
    int i = 2;
  }

  @TargetClass(FieldTarget.class)
  static class FieldHooker {
    @FieldRef("i")
    int iBack = 4;
  }

  /* field_unbind 用独立的字段对：all 模式下 field_bind 已经绑过同一个字段，
   * 再 prepare 一次 backupField 会返回 false（already backup）。 */
  static class FieldTarget2 {
    int j = 5;
  }

  @TargetClass(FieldTarget2.class)
  static class FieldHooker2 {
    @FieldRef("j")
    int jBack = 6;
  }

  /* ocean_*：OceanTracker AddListener / syncTrace / RemoveListener */
  static final class CountingSinker extends OceanSinker {
    @Override
    public void call(MethodCallContext context, Member member) {
    }
  }

  /* instrumentation_*：hookInstruction → settleInsState → AddListener/RemoveListener */
  static class InsTarget {
    int getC() {
      return 3;
    }
  }

  /* jit_clone：@StaticMethodHookBackup + hookerBackupExec=JIT → Jit::GetCloneMethod */
  static class JitCloneTarget {
    static int calc(int a) {
      return a + 3;
    }
  }

  @TargetClass(value = JitCloneTarget.class, hookerBackupExec = ExecutionOption.JIT_BASELINE)
  static class JitCloneHooker {
    @StaticMethodHookBackup
    static int calc(int a) {
      return calc(a) + 3;
    }
  }

  /* transaction_stw：静态 hooker + 已初始化目标（无其它 STW），靠显式
   * transactionEnd(true, true) 触发提交期的 code flush SuspendAll。 */
  static class TxTarget {
    static int calc(int a) {
      return a + 4;
    }
  }

  static class TxHooker {
    @StaticMethodHook
    static int calc(int a) {
      return a + 400;
    }
  }

  /* ------------------------------------------------------------------ */
  /* 用例驱动                                                            */
  /* ------------------------------------------------------------------ */

  private static InstructionListener insListener;
  private static CountingSinker oceanSinker;
  private static final List<String> failures = new ArrayList<>();

  public static void test() throws Exception {
    String selector = trim(getProp(CASE_PROP));
    if ("clear".equals(selector)) {
      clearState();
      log("CASE state cleared");
      return;
    }
    boolean all = selector.isEmpty() || "all".equals(selector);
    if (all && !gateSupported()) {
      /* 默认套件里不制造"库没门控钩子"的 FATAL：旧库/陈旧 APK 直接 SKIP
       * （显式 suspendcase 选择时仍然跑 —— pre-fix 矩阵靠它拿 FATAL 证据）。 */
      throw new TestRunner.SkipException(
          "framework lib has no alb_stw_diag_hold_long_native; SuspendAllStuckTest needs it "
              + "(use debug.albatross.suspendcase=<case> to force a single case)");
    }
    List<String> selected = all
        ? new ArrayList<>(Arrays.asList(CASES))
        : new ArrayList<>(Arrays.asList(selector.split(",")));
    Set<String> seen = loadState();
    failures.clear();
    for (String name : selected) {
      name = trim(name);
      if (name.isEmpty()) {
        continue;
      }
      if (!Arrays.asList(CASES).contains(name)) {
        throw new IllegalArgumentException("unknown suspend case: " + name);
      }
      if (seen.contains(name)) {
        caseStatus(name, "skip", "reason=already-recorded");
        continue;
      }
      runCase(name);
    }
    if (!failures.isEmpty()) {
      throw new AssertionError("suspend cases failed: " + failures);
    }
  }

  private static void runCase(String name) throws Exception {
    caseStatus(name, "begin", null);
    appendState("START " + name);
    boolean gateAtStart = false;
    try {
      prepare(name);
      gateAtStart = gateActive();
      startStuckThread();
      /* 采样自旋线程进入 @FastNative 后是否登记了停世界门控：
       * 门控在 native 侧拒掉本次调用后，主线程若在返回 Java/构造异常时恰好撞上
       * 后台 GC checkpoint，会被 @FastNative 自旋线程拖满 SPIN_MS(30s)；到点退出时
       * 自旋线程先清门控再放行 GC，等主线程进入 catch 时现查 gateActive() 已成 false，
       * 把预期门控拒绝误判成失败。记住本轮 gateHeld，且重试时传 false，确保真失败仍暴露。 */
      boolean gateHeld = gateActive();
      Throwable deferred = null;
      try {
        execute(name, gateHeld);
      } catch (DeferredException e) {
        deferred = e;
      } finally {
        stopSpinAndWait();
      }
      if (deferred != null) {
        caseStatus(name, "begin", "deferred-gate=" + gateAtStart
            + ",msg=" + deferred.getMessage());
        /* 门控把"必须停世界"的操作拒了：停掉卡锁线程后按调用方约定重试一次。 */
        execute(name, false);
        caseStatus(name, "ok", "note=deferred-then-ok");
      } else {
        caseStatus(name, "ok", gateAtStart ? "note=gate-active" : null);
      }
    } catch (Throwable t) {
      stopSpinAndWait();
      failures.add(name + ": " + t);
      caseStatus(name, "fail", "err=" + t);
      Log.w(TAG, "SuspendAllStuckTest: case " + name + " failed", t);
    } finally {
      cleanup(name);
      appendState("END " + name);
    }
  }

  /** 收尾：让下一个 CASE 从干净状态开始（都在卡锁线程停掉之后执行）。 */
  private static void cleanup(String name) {
    try {
      switch (name) {
        case "ocean_trace":
        case "ocean_sync":
        case "ocean_stop":
          OceanTracker.stopTraceMe();
          break;
        case "ocean_global":
          OceanTracker.stopTraceGlobal();
          break;
        case "instrumentation_hook":
        case "instrumentation_unhook":
          if (insListener != null) {
            insListener.unHook();
            insListener = null;
          }
          break;
        default:
          break;
      }
    } catch (Throwable t) {
      Log.w(TAG, "SuspendAllStuckTest: cleanup " + name + " failed: " + t);
    }
  }

  /** 必须在启动卡锁线程之前完成（这些准备动作自己可能停世界，但此时还没有卡锁线程）。 */
  private static void prepare(String name) throws Exception {
    switch (name) {
      case "field_unbind": {
        Field jback = FieldHooker2.class.getDeclaredField("jBack");
        if (!Albatross.backupField(FieldTarget2.class.getDeclaredField("j"), jback)) {
          throw new IllegalStateException("field_unbind prepare: backupField failed");
        }
        break;
      }
      case "ocean_trace":
      case "ocean_global": {
        if (!OceanTracker.init(0)) {
          throw new IllegalStateException("OceanTracker.init(0) failed");
        }
        break;
      }
      case "ocean_sync": {
        /* syncTrace 自己的 STW 在 ocean_tracer.cpp:1566；traceMe 的 AddListener 先在这里
         * （无卡锁线程）完成，CASE 才能把 1566 单独暴露出来。 */
        if (!OceanTracker.init(0)) {
          throw new IllegalStateException("OceanTracker.init(0) failed");
        }
        oceanSinker = new CountingSinker();
        if (!OceanTracker.traceMe(oceanSinker, EventType.CALL)) {
          throw new IllegalStateException("ocean_sync prepare: traceMe failed");
        }
        break;
      }
      case "ocean_stop": {
        /* 停表/摘监听器的 CASE：先把 trace 起起来（此时无卡锁线程，AddListener 正常完成） */
        if (!OceanTracker.init(0)) {
          throw new IllegalStateException("OceanTracker.init(0) failed");
        }
        oceanSinker = new CountingSinker();
        if (!OceanTracker.traceMe(oceanSinker, EventType.CALL)) {
          throw new IllegalStateException("ocean_stop prepare: traceMe failed");
        }
        break;
      }
      case "instrumentation_unhook": {
        insListener = newListener();
        Method getC = InsTarget.class.getDeclaredMethod("getC");
        if (!Albatross.hookInstruction(getC, 0, insListener)) {
          throw new IllegalStateException("instrumentation_unhook prepare: hookInstruction failed");
        }
        break;
      }
      case "jit_clone": {
        /* 目标类先初始化，避免 hook 安装先撞 ensureMethodClassInit 的写点 */
        JitCloneTarget.calc(1);
        break;
      }
      case "transaction_stw": {
        TxTarget.calc(1);
        break;
      }
      default:
        break;
    }
  }

  private static boolean isGated(boolean gateHeld) {
    return gateHeld || gateActive();
  }

  private static void execute(String name, boolean gateHeld) throws Throwable {
    switch (name) {
      case "hookClass_nonstatic": {
        /* 返回值 = 本次装上/触发的 hook 数（>=0 都是成功；负值才是失败码） */
        int r = Albatross.hookClass(NonStaticHooker.class, NonStaticTarget.class);
        if (r < 0) {
          throw new IllegalStateException("hookClass_nonstatic returned " + r);
        }
        break;
      }
      case "hookClass_static": {
        int r = Albatross.hookClass(StaticHooker.class, UninitStaticTarget.class);
        if (r < 0) {
          throw new IllegalStateException("hookClass_static returned " + r);
        }
        break;
      }
      case "backup_instance": {
        Method target = BackupInstanceTarget.class.getDeclaredMethod("calc", int.class);
        Method backup = BackupInstanceBackup.class.getDeclaredMethod("calc", int.class);
        /* check=false：backup 的 declaring class 与 target 不同，参数兼容性检查会拒绝 */
        if (!Albatross.backup(target, backup, false, false, null, DO_NOTHING, CURRENT)
            && !isGated(gateHeld)) {
          throw new IllegalStateException("backup_instance returned false");
        }
        break;
      }
      case "backup_static": {
        Method target = UninitBackupTarget.class.getDeclaredMethod("sCalc", int.class);
        Method backup = BackupStaticBackup.class.getDeclaredMethod("sCalc", int.class);
        if (!Albatross.backup(target, backup, false, false, null, DO_NOTHING, CURRENT)
            && !isGated(gateHeld)) {
          throw new IllegalStateException("backup_static returned false");
        }
        break;
      }
      case "assignable": {
        /* 非事务路径：setHookerAssignableNative 直接清 hooker 的 super（返回 -2） */
        Albatross.addAssignableHooker(AssignableHooker.class, AssignableTarget.class);
        break;
      }
      case "field_bind": {
        Field iback = FieldHooker.class.getDeclaredField("iBack");
        try {
          Albatross.backupField(FieldTarget.class.getDeclaredField("i"), iback);
        } catch (RuntimeException e) {
          if (isGated(gateHeld)) {
            throw new DeferredException(String.valueOf(e.getMessage()));
          }
          throw e;
        }
        break;
      }
      case "field_unbind": {
        int restored = Albatross.unBackupHookerFieldNative(FieldHooker2.class);
        if (restored == 0 && isGated(gateHeld)) {
          throw new DeferredException("field restore gated");
        }
        break;
      }
      case "ocean_trace": {
        if (oceanSinker == null) {
          oceanSinker = new CountingSinker();
        }
        if (!OceanTracker.traceMe(oceanSinker, EventType.CALL)) {
          if (isGated(gateHeld)) {
            throw new DeferredException("traceMe (AddListener) gated");
          }
          throw new IllegalStateException("traceMe returned false");
        }
        break;
      }
      case "ocean_sync": {
        OceanTracker.syncTrace();
        break;
      }
      case "ocean_global": {
        if (!OceanTracker.traceGlobal(new CountingSinker(), EventType.CALL)) {
          if (isGated(gateHeld)) {
            throw new DeferredException("traceGlobal (AddListener) gated");
          }
          throw new IllegalStateException("traceGlobal returned false");
        }
        break;
      }
      case "ocean_stop": {
        if (!OceanTracker.stopTraceMe() && isGated(gateHeld)) {
          throw new DeferredException("stopTraceMe (RemoveListener) gated");
        }
        break;
      }
      case "instrumentation_hook": {
        insListener = newListener();
        Method getC = InsTarget.class.getDeclaredMethod("getC");
        if (!Albatross.hookInstruction(getC, 0, insListener)) {
          if (isGated(gateHeld)) {
            throw new DeferredException("hookInstruction (AddListener) gated");
          }
          throw new IllegalStateException("hookInstruction returned false");
        }
        break;
      }
      case "instrumentation_unhook": {
        if (insListener == null) {
          prepare("instrumentation_unhook");
        }
        insListener.unHook();
        break;
      }
      case "jit_clone": {
        int r = Albatross.hookClass(JitCloneHooker.class, JitCloneTarget.class);
        if (r < 0) {
          throw new IllegalStateException("jit_clone hookClass returned " + r);
        }
        break;
      }
      case "transaction_stw": {
        /* 外层事务 + 内层 hookClass：任务留在本线程队列，外层 End 显式要求挂起提交
         * （FLAG_SUSPEND_VM 语义，线上配置）。 */
        Albatross.transactionBegin();
        boolean done = false;
        try {
          Albatross.hookClass(TxHooker.class, TxTarget.class);
          done = true;
        } finally {
          Albatross.transactionEnd(done, true);
        }
        break;
      }
      default:
        throw new IllegalArgumentException("unknown suspend case: " + name);
    }
  }

  private static InstructionListener newListener() {
    return new InstructionListener(true) {
      @Override
      public void onEnter(Member method, Object self, int dexPc, InvocationContext invocationContext) {
      }
    };
  }

  /* ------------------------------------------------------------------ */
  /* 卡锁线程                                                            */
  /* ------------------------------------------------------------------ */

  private static void startStuckThread() throws Exception {
    final boolean holdGate = !"1".equals(trim(getProp(NOGATE_PROP)));
    Thread t = new Thread(new Runnable() {
      @Override
      public void run() {
        spinMs(SPIN_MS, holdGate);
      }
    }, "SuspendAllStuck");
    t.setDaemon(true);
    t.start();
    long deadline = System.currentTimeMillis() + SPIN_ENTER_TIMEOUT_MS;
    while (!spinActive()) {
      if (System.currentTimeMillis() > deadline) {
        throw new IllegalStateException("spin thread did not enter @FastNative in time");
      }
      Thread.sleep(1);
    }
  }

  private static void stopSpinAndWait() throws InterruptedException {
    stopSpin();
    long deadline = System.currentTimeMillis() + 5000;
    while (spinActive() && System.currentTimeMillis() < deadline) {
      Thread.sleep(1);
    }
  }

  /* ------------------------------------------------------------------ */
  /* 状态文件 / 日志                                                      */
  /* ------------------------------------------------------------------ */

  private static Set<String> loadState() {
    Set<String> names = new HashSet<>();
    File f = new File(STATE_FILE);
    if (!f.isFile()) {
      return names;
    }
    try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
      String line;
      while ((line = raf.readLine()) != null) {
        line = line.trim();
        if (line.startsWith("START ") || line.startsWith("END ")) {
          names.add(line.substring(6).trim());
        }
      }
    } catch (Throwable e) {
      Log.w(TAG, "SuspendAllStuckTest: read state failed: " + e);
    }
    return names;
  }

  private static void appendState(String line) {
    try (FileOutputStream fos = new FileOutputStream(STATE_FILE, true)) {
      fos.write((line + "\n").getBytes("UTF-8"));
      fos.getFD().sync();
    } catch (Throwable e) {
      Log.w(TAG, "SuspendAllStuckTest: write state failed: " + e);
    }
    /* 运行器可能一次以 root(su)、一次以 shell 跑；state 文件必须两边都能读写。 */
    File f = new File(STATE_FILE);
    f.setReadable(true, false);
    f.setWritable(true, false);
  }

  private static void clearState() {
    File f = new File(STATE_FILE);
    if (f.exists() && !f.delete()) {
      Log.w(TAG, "SuspendAllStuckTest: clear state failed");
    }
  }

  /** 逐 CASE 上报：走 TestRunner 的协议行，java 测试宿主 的进度过滤器会打印出来。 */
  private static void caseStatus(String name, String status, String extra) {
    String line = "RUN_TEST case: " + CASE_ROOT + " " + status + " " + name
        + (extra == null ? "" : " " + extra);
    TestRunner.report(line);
    System.out.println("CASE_LOG " + line);
    System.out.flush();
  }

  private static void log(String line) {
    System.out.println("CASE_LOG " + line);
    System.out.flush();
    Log.i(TAG, "SuspendAllStuckTest: " + line);
  }

  private static String trim(String s) {
    return s == null ? "" : s.trim();
  }
}
