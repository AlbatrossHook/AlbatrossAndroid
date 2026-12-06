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

import android.os.Build;
import android.os.Debug;
import android.os.Process;

import java.io.File;
import java.lang.reflect.Member;
import java.lang.reflect.Method;

import qing.albatross.annotation.StaticMethodHookBackup;
import qing.albatross.annotation.TargetClass;
import qing.albatross.core.Albatross;
import qing.albatross.core.InstructionListener;
import qing.albatross.core.InvocationContext;

/**
 * ART 仪器化/失效路径与 hook 共存：ART 在仪器化级别变化时会批量重写**所有**方法的
 * entry（{@code Instrumentation::UpdateStubs → InstallStubsClassVisitor → InstallStubsForMethod}，
 * 以及 {@code JitCodeCache::InvalidateAllCompiledCode}），判据是
 * {@code CodeSupportsEntryExitHooks(entry, method)} —— 我们的 hook trampoline / dyn trampoline
 * 不在白名单里，会被直接换成解释桥，hook 静默消失（备份/还原链与目标方法就此脱节）。
 *
 * <p>可达触发（均无需 root、无需调试器）：
 * <ul>
 *   <li>{@code Debug.startMethodTracing()}（方法跟踪启停 → EnableMethodTracing/DisableMethodTracing
 *       → ConfigureStubs → UpdateStubs；A14 trace.cc 在非 debuggable 运行时还会直接
 *       InvalidateAllCompiledCode）；</li>
 *   <li>指令级 hook（kDexPcMoved 监听器）装卸 → 同一 ConfigureStubs 路径；</li>
 *   <li>调试器 attach/detach、JVMTI、任何 entry/exit 仪器化需求。</li>
 * </ul>
 *
 * <p>复现矩阵（2026-10-04，宿主进程路由 JIT 宿主--jit）：
 * <b>API 37 上 {@code hookVsMethodTracing} FAIL</b>，
 * API 35/34 同用例 PASS。失败即为缺陷复现，不是环境问题；JIT 未开或跟踪起不来的环境会
 * throw {@link TestRunner#skip}。
 *
 * <p><b>2026-10-21 补：A14（API 34）的 32 位进程根本没有可用方法跟踪。</b>该版本
 * {@code Trace::Start → InitializeTimestampCounters} 的 arm32 分支裸执行
 * {@code mrc p15,0,r0,c14,c0,0} 读 CNTFRQ，而这条指令在 AArch32 EL0 上是 UNDEFINED（内核只对
 * 32 位进程关掉用户态访问，64 位进程的 {@code mrs cntfrq_el0} 照常），于是在 libart 里
 * SIGILL(ILL_ILLOPC) 直接拖崩进程，Java 侧拦不住（AOSP b/289178149，A15 起才改成
 * clock_gettime；A13 的 trace.cc 没有这条路径）。{@code hookVsMethodTracing} 因此在
 * API 34 + 32 位进程下先探针判定并 skip，其余两条子用例（INS 监听器装卸同样走
 * ConfigureStubs）继续覆盖"仪器化重写 entry 后 hook 是否还活着"。判据与证据见
 * 。
 */
public class JitInvalidateTest {

  /** 本进程能否读通用定时器频率计数器；探针实现见 demo/src/main/cpp/entry.c（带信号保护）。 */
  static native boolean timestampCounterReadable();

  /**
   * 只有 A14(34) 的 arm32 分支裸读 CNTFRQ：A13 没有该路径，A15+ 已改 clock_gettime。
   * 版本与位宽先挡一道，避免在没这条缺陷的版本上做无谓探针／误 skip。
   */
  private static void dumpAllThreads() {
    Thread.getAllStackTraces();
  }

  static boolean methodTracingUsable() {
    if (Build.VERSION.SDK_INT != 34 || Process.is64Bit())
      return true;
    boolean readable;
    try {
      readable = timestampCounterReadable();
    } catch (Throwable error) {
      // 探针不可用（native 库没加载等）时不赌：宁可跳过也不用 SIGILL 拖崩进程
      Albatross.log("JitInvalidate: timestampCounterReadable failed: " + error);
      return false;
    }
    if (!readable)
      Albatross.log("JitInvalidate: CNTFRQ 不可读（A14 arm32 ART 会 SIGILL），跳过方法跟踪用例");
    return readable;
  }

  static void check(boolean cond, String msg) {
    if (!cond)
      throw new AssertionError(msg);
  }

  static class T {
    static int factor = 3;

    /** hook 靶子：足够“重”，让 ART 愿意 JIT；数值可复算。 */
    static int compute(int a) {
      int r = a + factor;
      for (int i = 0; i < 24; i++)
        r = r * 31 + i;
      return r;
    }

    /** INS hook 靶子（与 compute 无关，避免互相干扰）。 */
    static int ins(int a) {
      return a + 1;
    }

    /** JIT 编译/失效往返的 churn 靶子：不能是被 hook 的方法（decompile 会摘掉它自己的 hook）。 */
    static int churn(int a) {
      int r = a ^ 0x5a5a;
      for (int i = 0; i < 12; i++)
        r = r * 7 + i;
      return r;
    }
  }

  @TargetClass(T.class)
  static class TH {
    @StaticMethodHookBackup
    static int compute(int a) {
      return compute(a) + 1000;
    }
  }

  /**
   * 确保 m 有 JIT 代码（JIT 未开启时调用方 skip）。
   * 调用方必须先 {@link #warmup()}：静态方法的声明类未"可见初始化"时 ART 拒绝编译。
   */
  static void ensureJit(Method m) throws Exception {
    Albatross.decompileMethod(m, false);
    for (int i = 0; i < 6 && Albatross.entryPointFromQuickCompiledCode(m) == 0; i++) {
      Albatross.compileMethod(m);
      if (Albatross.entryPointFromQuickCompiledCode(m) == 0)
        Thread.sleep(30);
    }
    if (Albatross.entryPointFromQuickCompiledCode(m) == 0)
      throw TestRunner.skip("JIT 未开启或编译未生效（entry=0）");
  }

  /** 让靶子类完成（可见）初始化并第一次执行：ART 对未可见初始化的静态方法不编译。 */
  static void warmup() {
    T.factor = 3;
    T.compute(1);
    T.ins(1);
    T.churn(1);
  }

  static String entryOf(Method m) {
    return "0x" + Long.toHexString(Albatross.entryPointFromQuickCompiledCode(m));
  }

  /** 跟踪文件目录：app 进程用自身 cache 目录（反射取 Application），宿主进程用 /data/local/tmp。 */
  static File traceFile() {
    File appCache = null;
    try {
      Class<?> activityThread = Class.forName("android.app.ActivityThread");
      Method currentApplication = activityThread.getDeclaredMethod("currentApplication");
      currentApplication.setAccessible(true);
      Object app = currentApplication.invoke(null);
      if (app != null) {
        Method getCacheDir = app.getClass().getMethod("getCacheDir");
        appCache = (File) getCacheDir.invoke(app);
      }
    } catch (Throwable ignore) {
    }
    File[] dirs = new File[]{appCache, new File("/data/local/tmp"),
        new File(System.getProperty("java.io.tmpdir", "/data/local/tmp"))};
    for (File dir : dirs) {
      if (dir != null && dir.isDirectory() && dir.canWrite())
        return new File(dir, "alb-jit-invalidate.trace");
    }
    return new File("alb-jit-invalidate.trace");
  }

  /** 反射取 VMDebug.getMethodTracingMode（@hide；0=none 1=method 2=sampling），失败返回 -1。 */
  static int tracingMode() {
    try {
      Method m = Debug.class.getDeclaredMethod("getMethodTracingMode");
      m.setAccessible(true);
      Object v = m.invoke(null);
      return v instanceof Integer ? (Integer) v : -1;
    } catch (Throwable ignore) {
      return -1;
    }
  }

  /**
   * hook 之后启动/停止方法跟踪；未修前（A36+）跟踪一开始，靶子方法与未 hook 探针的 entry
   * 双双被 ART 换成解释桥，hook 静默失效（返回原值）。
   *
   * <p><b>用例顺序：hookVsMethodTracing 必须最先跑。</b>ART 方法跟踪会话若在本类 JIT churn
   * （INS listener 装卸、compileMethod/decompileMethod 往返）之后再启动，A15 的 per-thread
   * trace buffer 会出现混合步长记录——instrumentation-active 期编译的 debuggable JIT 代码内联写
   * 2-word fast 记录，其余方法走 3-word 慢速桩；PreProcessTraceForMethodInfos 按 clock_source
   * 的统一步长回放，踩到 wall 时间戳就把它们当 ArtMethod* 解引用，SIGSEGV 拖崩整个进程
   * 。
   * 先跑跟踪（此时 JIT 代码都还是非 instrumentation 态编译的，记录均匀），停止之后再做 churn。
   */
  public static void test() {
    TestRunner.run("hookVsMethodTracing", () -> {
      if (!methodTracingUsable())
        throw TestRunner.skip("本机 32 位进程读不到 CNTFRQ：A14 的 art::Trace::Start 裸读 CP15 会"
            + " SIGILL(ILL_ILLOPC) 拖崩进程（AOSP b/289178149，A15 起才改 clock_gettime）");
      warmup();
      Method m = T.class.getDeclaredMethod("compute", int.class);
      Method probe = T.class.getDeclaredMethod("churn", int.class);
      ensureJit(m);
      ensureJit(probe);
      int base = T.compute(7);
      check(Albatross.hookClass(TH.class, T.class) >= 1, "hookClass 失败");
      File trace = traceFile();
      try {
        check(T.compute(7) == base + 1000,
            "hook 未生效（安装后）：期望 " + (base + 1000) + " 实际 " + T.compute(7));
        String entryBefore = entryOf(m);
        // probe 是未 hook 的 JIT 方法：ART 若批量重写 entry，它应当也被换成解释桥（entry 变 0）
        Albatross.log("JitInvalidate: 装 hook 后 entry=" + entryBefore + " v=" + T.compute(7)
            + " probe=" + entryOf(probe));
        Debug.startMethodTracing(trace.getAbsolutePath(), 4 * 1024 * 1024);
        int mode = tracingMode();
        Albatross.log("JitInvalidate: 开跟踪后 mode=" + mode + " entry=" + entryOf(m)
            + " v=" + T.compute(7) + " probe=" + entryOf(probe));
        // 注意：非 streaming 模式下 stop 前文件长度恒为 0，且部分 ROM 上 getMethodTracingMode
        // 反射失败恒 -1——两者都不能证明"跟踪未激活"。只有 mode==0 或 trace 文件根本没被创建
        // 才能判未激活；其余情况必须继续执行并在 finally 无条件 stop（否则会话泄漏，异步
        // writer 线程在后续测试里解引用悬空记录拖崩进程）。
        if (mode == 0 || !trace.exists()) {
          throw TestRunner.skip("方法跟踪未生效（mode=" + mode + " file=" + trace + "）");
        }
        int afterStart = T.compute(7);
        check(afterStart == base + 1000,
            "启动方法跟踪后 hook 失效：期望 " + (base + 1000) + " 实际 " + afterStart
                + "（entry " + entryBefore + " → " + entryOf(m) + "；ART 仪器化重写了方法 entry）");
        Debug.stopMethodTracing();
        int afterStop = T.compute(7);
        check(afterStop == base + 1000,
            "停止方法跟踪后 hook 失效：期望 " + (base + 1000) + " 实际 " + afterStop
                + "（entry=" + entryOf(m) + "）");
      } finally {
        stopTracingQuietly();
        unhookQuietly();
      }
    });

    TestRunner.run("hookVsInsListener", () -> {
      warmup();
      Method m = T.class.getDeclaredMethod("compute", int.class);
      Method ins = T.class.getDeclaredMethod("ins", int.class);
      ensureJit(m);
      int base = T.compute(7);
      check(Albatross.hookClass(TH.class, T.class) >= 1, "hookClass 失败");
      try {
        check(T.compute(7) == base + 1000, "hook 未生效（安装后）");
        InstructionListener listener = new InstructionListener(true) {
          @Override
          public void onEnter(Member method, Object self, int dexPc, InvocationContext invocationContext) {
          }
        };
        check(Albatross.hookInstruction(ins, 0, listener), "hookInstruction 失败");
        check(T.ins(1) == 2, "INS 靶子执行异常");
        listener.unHook();
        int after = T.compute(7);
        check(after == base + 1000,
            "指令监听器装卸后 annotation hook 失效：期望 " + (base + 1000) + " 实际 " + after
                + "（entry=" + entryOf(m) + "）");
      } finally {
        unhookQuietly();
      }
    });

    TestRunner.run("hookVsDumpAndChurn", () -> {
      warmup();
      Method m = T.class.getDeclaredMethod("compute", int.class);
      Method churn = T.class.getDeclaredMethod("churn", int.class);
      ensureJit(m);
      ensureJit(churn);
      int base = T.compute(7);
      check(Albatross.hookClass(TH.class, T.class) >= 1, "hookClass 失败");
      try {
        for (int round = 0; round < 40; round++) {
          // 栈遍历（GetOatQuickMethodHeader 路径）+ 堆 GC + 无关方法的 JIT 编译/失效往返
          dumpAllThreads();
          if ((round & 3) == 0)
            System.gc();
          Albatross.decompileMethod(churn, false);
          Albatross.compileMethod(churn);
          T.churn(3);   // 副作用：让 churn 方法真的被调用（JIT 代码进入缓存）
          int got = T.compute(7);
          check(got == base + 1000,
              "第 " + round + " 轮后 hook 失效：期望 " + (base + 1000) + " 实际 " + got
              + "（entry=" + entryOf(m) + "）");
        }
      } finally {
        unhookQuietly();
      }
    });

    TestRunner.run("hookJitRecompileChurn", () -> {
      /* 被 hook 的 JIT 方法自身被强制重编译：旧 JIT 代码变 zombie，随后的编译/失效 churn
       * 让代码缓存回收把它释放。此时跳板里保存的 originEntry / 备份槽仍指向旧代码 ——
       * 修复前 backup 调用会跳进已释放的 jit-cache 页；修复后
       * FreeCode 钩子把槽降级到解释桥，backup 语义不变。
       * 判定以"进程存活 + 调用可用"为主：重编译后 hook 是否迁移到新代码属于另一层语义
       * （值 == base+1000：hook 仍在；== base：重编译换装了未挂钩的新代码），两者都不算
       * 失败；崩进程/返回错值（既非 base 也非 base+1000）才是失败。 */
      warmup();
      Method m = T.class.getDeclaredMethod("compute", int.class);
      Method churn = T.class.getDeclaredMethod("churn", int.class);
      ensureJit(m);
      ensureJit(churn);
      int base = T.compute(7);
      check(Albatross.hookClass(TH.class, T.class) >= 1, "hookClass 失败");
      try {
        check(T.compute(7) == base + 1000, "hook 未生效（安装后）");
        for (int round = 0; round < 40; round++) {
          Albatross.compileMethod(m);      // 靶子自身重编译：旧 JIT 代码 zombie 化
          Albatross.decompileMethod(churn, false);
          Albatross.compileMethod(churn);  // churn 的失效/编译往返推动代码缓存回收
          T.churn(3);
          if ((round & 3) == 0)
            System.gc();
          int got = T.compute(7);
          Albatross.log("JitInvalidate: recompile round=" + round + " v=" + got + " entry=" + entryOf(m));
          check(got == base || got == base + 1000,
              "第 " + round + " 轮 backup 调用返回错值：期望 " + base + " 或 " + (base + 1000)
              + " 实际 " + got + "（entry=" + entryOf(m) + "；跳板备份槽疑似指向已释放代码）");
        }
      } finally {
        unhookQuietly();
      }
    });
  }

  /** 无条件停跟踪：部分 ROM 上 getMethodTracingMode 反射恒 -1，按 mode 门控会漏停（会话泄漏）。 */
  static void stopTracingQuietly() {
    try {
      Debug.stopMethodTracing();
    } catch (Throwable ignore) {
    }
  }

  static void unhookQuietly() {
    try {
      Albatross.unhookClass(TH.class, T.class);
    } catch (Throwable ignore) {
    }
  }
}
