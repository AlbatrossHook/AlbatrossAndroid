package qing.albatross.demo;

import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import qing.albatross.core.Albatross;

/**
 * 回归：从框架自己的 JNI native 里发起 JIT 编译时，"编译后必须把线程送回 kNative"这条归位。
 *
 * <p>背景：`Jit::CompileMethod` 的调用点都在框架的 JNI native 里（进来时线程是 kNative），
 * 而 ART 的编译路径会把调用线程**留在 kRunnable** —— `JitCodeCache::Reserve`（每次编译都要
 * 分配代码）无条件开一个 `ScopedThreadSuspension sts(self, kSuspended)`，其析构是
 * `TransitionFromSuspendedToRunnable()`（A13 `jit_code_cache.cc:946`、A17 `:1056`）。
 * 于是"编译返回后线程是 Runnable"是**必然**，框架必须按 ART 的转场入口
 * （`artJniMethodStart` ≡ `TransitionFromRunnableToSuspended(kNative)`）把它送回去。
 *
 * <p>归位失效时（2026-10-11 修的 bug：判据按固定位位置 + `kRunnable(=0)` 比较，两种 ART 布局
 * 下都恒不成立）线程留在 Runnable：任何线程的 checkpoint 请求（GC 的
 * `CaptureThreadRootsForMarking` / `RevokeThreadLocalMarkStacks` 都会 `RunCheckpoint` 到所有
 * 线程）都会落到它头上，而它实际在 native 里、没有任何 checkpoint 点 —— 等它从这个 native
 * 退出时命中 ART 的
 * `FATAL "Transitioning to Runnable with checkpoint flag"`（真机 system_server tombstone
 * 现场：`mockLock`/`mockBatteryInfo`/插件 attach 的 `transactionEnd` 返回处）。
 *
 * <p>用例把那个窄窗口反复打出来：`decompileMethod → compileMethod` 每次调用都是一个 JNI
 * native（= 一个归位窗口；方法池轮换 + 先 decompile，保证每次都是**真编译** —— 已在编译态的
 * 方法会被 ART 直接跳过、不再分配代码），另有线程同时用 GC 逼出 checkpoint 请求。
 * 归位失效时表现为**原生崩 SIGABRT**（无 Java 异常、无断言失败），归位正常则跑完不崩。
 * 框架侧配套的一次性 logcat 留痕
 * `jit: ART compile path left thread Runnable (...) restoring kNative` 说明窗口确实被触发过。
 *
 * <p>判据与取证
 */
public class JitStateRestoreTest {

  static class T {
    static int factor = 3;

    // 8 个"够重"的 JIT 靶子：池轮换让每次 compileMethod 都落到不同方法上（真编译）
    static int f0(int a) { return mix(a + factor, 0x5a5a); }
    static int f1(int a) { return mix(a ^ 0x1234, 0x1111); }
    static int f2(int a) { return mix(a * 3 + factor, 0x2222); }
    static int f3(int a) { return mix(a - 7, 0x3333); }
    static int f4(int a) { return mix(a | 0x0f0f, 0x4444); }
    static int f5(int a) { return mix(a & 0x7fff, 0x5555); }
    static int f6(int a) { return mix(a + a + 1, 0x6666); }
    static int f7(int a) { return mix(-a, 0x7777); }

    private static int mix(int a, int salt) {
      int r = a ^ salt;
      for (int i = 0; i < 24; i++)
        r = r * 31 + i;
      return r;
    }
  }

  public static void test() {
    TestRunner.run("compileVsGc", JitStateRestoreTest::compileVsGc);
  }

  private static void compileVsGc() throws Exception {
    // 可见初始化：ART 对未"可见初始化"的静态方法不编译
    T.f0(1); T.f1(1); T.f2(1); T.f3(1); T.f4(1); T.f5(1); T.f6(1); T.f7(1);
    Method[] pool = new Method[8];
    for (int i = 0; i < pool.length; i++)
      pool[i] = T.class.getDeclaredMethod("f" + i, int.class);
    boolean entryObservable = false;
    for (Method m : pool) {
      Albatross.decompileMethod(m, false);
      for (int i = 0; i < 8 && Albatross.entryPointFromQuickCompiledCode(m) == 0; i++) {
        Albatross.compileMethod(m);
        if (Albatross.entryPointFromQuickCompiledCode(m) == 0)
          Thread.sleep(30);
      }
      if (Albatross.entryPointFromQuickCompiledCode(m) != 0)
        entryObservable = true;
    }
    // 有些 ROM/进程里编译**尝试**在 Reserve 之后就失败（`compileMethod` 返 false、entry 恒 0，
    // 实测 realme A13 的 app 进程就是这种），但"编译尝试"本身照样会走 JitCodeCache::Reserve
    // —— 也就是照样会开归位窗口。所以这里不 skip：照常 churn，把观测记进日志，
    // 本用例真正的断言是"进程扛得住这轮 churn（不原生崩）"。
    Albatross.log("JitStateRestore: entryObservable=" + entryObservable
        + (entryObservable ? "" : "（本进程编译未生效；仍继续 churn，编译尝试同样进归位窗口）"));

    final int expected = T.f0(7);
    final AtomicBoolean stop = new AtomicBoolean(false);
    final AtomicLong iters = new AtomicLong();
    final AtomicLong attempts = new AtomicLong();
    final AtomicLong compiled = new AtomicLong();
    Thread[] hammers = new Thread[2];
    for (int i = 0; i < hammers.length; i++) {
      hammers[i] = new Thread(() -> {
        long ballast = 0;
        while (!stop.get()) {
          // checkpoint 请求来自 GC 一侧；分配压小并留在常规堆（<12KB 不进 LOS）：
          // 每轮 256KB 的大对象锤会把 API29 模拟器的 LOS 打爆 OOM，与本用例要抓的缺陷无关
          System.gc();
          byte[] chunk = new byte[4 * 1024];
          ballast += chunk.length;
        }
        if (ballast < 0)
          throw new AssertionError();
      }, "jit-state-gc");
      hammers[i].setDaemon(true);
      hammers[i].start();
    }
    try {
      long deadline = System.currentTimeMillis() + StressSoak.ms(15000, 60000);
      int i = 0;
      while (System.currentTimeMillis() < deadline) {
        Method m = pool[i++ & 7];
        // 先 decompile：只有"已摘掉编译代码"的方法再 compile 才会真的重新分配代码
        // （已编译的方法会被 ART 的 NotifyCompilationOf 直接挡掉，走不到 Reserve）。
        Albatross.decompileMethod(m, false);
        if (Albatross.entryPointFromQuickCompiledCode(m) != 0)
          continue;                                  // decompile 没生效：本轮的 compile 会被挡掉
        attempts.incrementAndGet();                   // 一次真编译尝试（必然走 Reserve/归位窗口）
        if (Albatross.compileMethod(m) && Albatross.entryPointFromQuickCompiledCode(m) != 0)
          compiled.incrementAndGet();
        long n = iters.incrementAndGet();
        if ((n & 0x3f) == 0 && T.f0(7) != expected)
          throw new AssertionError("靶子返回值被改变：" + T.f0(7));
      }
    } finally {
      stop.set(true);
      for (Thread t : hammers)
        t.join(2000);
    }
    Albatross.log("JitStateRestore: churn iters=" + iters.get()
        + " compileAttempts=" + attempts.get() + " compiled=" + compiled.get());
    check(attempts.get() > 0, "一次编译尝试都没有（attempts=0），用例没打到目标路径");
  }

  static void check(boolean cond, String msg) {
    if (!cond)
      throw new AssertionError(msg);
  }
}
