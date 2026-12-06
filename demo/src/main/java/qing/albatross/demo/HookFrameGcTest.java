package qing.albatross.demo;

import java.lang.reflect.Method;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import qing.albatross.annotation.MethodHook;
import qing.albatross.annotation.TargetClass;
import qing.albatross.core.Albatross;

/**
 * GC 栈遍历 × 被 hook 方法帧的回归。
 *
 * <p>背景（2026-11-01，A15 设备 现场 + 本机复现）：launch 注入带插件运行 ~10s 后，
 * GC 的 checkpoint（MarkCompact::CheckpointMarkThreadRoots / MarkingPause）在
 * {@link Albatross} 的取头 hook 里崩（GetObsoleteDexCache ← FindOatMethodFromDexFileFor ←
 * GetOatQuickMethodHeader_hook）。根因是栈遍历在某帧上拿到的方法槽/返回地址与帧布局不一致，
 * 步进后读到垃圾方法。
 *
 * <p>本用例把"被 hook 方法的帧停在栈上"做成确定性状态：N 个线程进入 hook 体后阻塞在
 * latch 上（hook 体帧 + 目标方法帧都在栈上），主线程反复 System.gc() 让 GC 从别的线程走这些帧。
 * 任何一步步进错位都会让进程在 GC 线程里 SIGSEGV（runner 判 CRASH）。
 *
 * <p>判定：所有线程都活着、hook 命中次数正确、无崩溃。发生崩溃时进程直接死，runner 报 CRASH。
 */
public class HookFrameGcTest {

  static final int THREADS = 6;
  static final int ROUNDS = 12;

  static final AtomicInteger hits = new AtomicInteger();
  static volatile CountDownLatch entered;
  static volatile CountDownLatch release;

  /** 靶子：调用点会被 JIT 编译；hook 后进入 H 的编译体。 */
  public static class Target {
    public static int work(int x) {
      return x + 1;
    }

    public static int idle(int x) {
      return x + 2;
    }
  }

  @TargetClass(Target.class)
  public static class TargetHook {
    @MethodHook(isStatic = true)
    public static int work(int x) {
      hits.incrementAndGet();
      CountDownLatch e = entered;
      CountDownLatch r = release;
      if (e != null) {
        e.countDown();
        try {
          // 停在 hook 体里：此时目标方法的帧（trampoline 改名后的帧）仍在栈上。
          r.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
        }
      }
      return x + 1000;
    }
  }

  static void check(boolean cond, String msg) {
    if (!cond)
      throw new AssertionError(msg);
  }

  public static void test() throws Exception {
    // 预热：让 target 的调用点与 hook 体都拿到 JIT 编译产物。
    long sum = 0;
    for (int i = 0; i < 30000; i++)
      sum += Target.work(i);
    check(sum == 30000L * 30001 / 2, "warmup sum " + sum);

    int count = Albatross.hookClass(TargetHook.class);
    check(count > 0, "hookClass returned " + count);
    try {
      for (int round = 0; round < ROUNDS; round++) {
        hits.set(0);
        entered = new CountDownLatch(THREADS);
        release = new CountDownLatch(1);
        final Throwable[] err = new Throwable[THREADS];
        Thread[] threads = new Thread[THREADS];
        for (int i = 0; i < THREADS; i++) {
          final int id = i;
          threads[i] = new Thread(() -> {
            try {
              check(Target.work(id) == id + 1000, "hooked result " + id);
            } catch (Throwable t) {
              err[id] = t;
            }
          }, "hook-gc-" + i);
          threads[i].start();
        }
        check(entered.await(10, TimeUnit.SECONDS), "threads did not enter the hook (round " + round + ")");
        // 所有线程都停在 hook 体里：反复 GC，每次 GC 都从 HeapTaskDaemon 走这些线程的栈。
        for (int g = 0; g < 6; g++) {
          System.gc();
          Thread.sleep(20);
        }
        release.countDown();
        for (Thread t : threads)
          t.join(10000);
        for (int i = 0; i < THREADS; i++)
          check(err[i] == null, "worker " + i + " failed: " + err[i]);
        check(hits.get() == THREADS, "hits=" + hits.get() + " round=" + round);
      }
    } finally {
      entered = null;
      release = null;
    }
  }
}
