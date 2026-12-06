package qing.albatross.demo;

import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicInteger;

import qing.albatross.annotation.MethodHook;
import qing.albatross.annotation.TargetClass;
import qing.albatross.core.Albatross;

/**
 * 反射/JNI 调用入口（art_quick_invoke_stub 建帧）× 被 hook 方法 × 并发 GC。
 *
 * <p>现场 diag（debug.albatross.oatdiag=1）里大量可疑帧的 pc 落在 libart 的
 * art_quick_invoke_stub 区域、method 是 Java 方法 —— 即“从 native/反射入口进 Java”的帧。
 * 这些帧的 frame size 由方法的 header 决定；被 hook 后方法的 entry 是框架跳板，
 * 取头路径可能拿不到正确的头。本用例把这条路径压到 GC 反复走栈的场景里。
 *
 * <p>判定：不崩、结果正确。崩了就是栈遍历误步进（rom 会留 tombstone）。
 */
public class HookReflectGcTest {

  static final int THREADS = 4;
  static final AtomicInteger hits = new AtomicInteger();

  static class Callee {
    static int value(int x) {
      return x + 1;
    }
  }

  @TargetClass(Callee.class)
  static class CalleeHook {
    @MethodHook(isStatic = true)
    static int value(int x) {
      hits.incrementAndGet();
      return x + 2000;
    }
  }

  static void check(boolean cond, String msg) {
    if (!cond)
      throw new AssertionError(msg);
  }

  public static void test() throws Exception {
    Method m = Callee.class.getDeclaredMethod("value", int.class);
    m.setAccessible(true);

    // 预热：直接调用与反射调用各跑一段（让两者都 JIT）。
    long sum = 0;
    for (int i = 0; i < 30000; i++)
      sum += Callee.value(i);
    check(sum == 30000L * 30001 / 2, "warmup sum " + sum);

    int hooked = Albatross.hookClass(CalleeHook.class);
    check(hooked > 0, "hookClass -> " + hooked);
    try {
      final Throwable[] err = new Throwable[THREADS];
      final boolean[] stop = new boolean[1];
      Thread[] workers = new Thread[THREADS];
      for (int i = 0; i < THREADS; i++) {
        final int id = i;
        workers[i] = new Thread(() -> {
          try {
            long s = id;
            while (!stop[0]) {
              int v = (int) (s & 0xffff);
              Object r = m.invoke(null, v);
              if (((Integer) r) != v + 2000)
                throw new AssertionError("reflective hook result " + r + " v=" + v);
              s += v;
            }
          } catch (Throwable t) {
            err[id] = t;
          }
        }, "reflect-gc-" + i);
        workers[i].start();
      }
      try {
        for (int g = 0; g < 200; g++) {
          System.gc();
          Thread.sleep(2);
        }
        check(hits.get() > 0, "hook 未命中（命中 0）");
      } finally {
        stop[0] = true;
        for (Thread t : workers)
          t.join(10000);
      }
      for (int i = 0; i < THREADS; i++)
        check(err[i] == null, "worker " + i + " failed: " + err[i]);
    } finally {
      Albatross.unhookClass(CalleeHook.class, Callee.class);
    }
  }
}
