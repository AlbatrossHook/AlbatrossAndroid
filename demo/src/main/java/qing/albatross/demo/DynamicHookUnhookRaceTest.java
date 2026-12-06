package qing.albatross.demo;

import java.lang.reflect.Method;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import qing.albatross.core.Albatross;
import qing.albatross.core.CallFrame;
import qing.albatross.core.MethodCallHook;
import qing.albatross.core.MethodHookCallback;

/**
 * 动态 hook 并发卸载 × 在途 after 分发的定向回归（确定性，不依赖概率窗口）。
 *
 * <p>修复前：after 链用 list.size()/get(i) 遍历。另一线程在 afterCall 执行期间摘回调，
 * 索引会移动——已经跑过的回调被再跑一次、被摘掉回调的 after 丢失；整链清空时还会越界，
 * 并把 AIOOBE 当成被 hook 方法自己抛的异常交给调用方（未捕获即 FATAL）。
 *
 * <p>修复后语义：每次调用在 dispatchBefore 取一次回调链快照，before/after 都按该快照
 * 执行——并发卸载/新增只影响后续调用，在途调用里每个回调的 before/after 恰好各一次。
 */
public class DynamicHookUnhookRaceTest {

  static int target(int v) {
    return v * 2 + 1;
  }

  private static void check(boolean cond, String msg) {
    if (!cond)
      throw new IllegalStateException(msg);
  }

  /**
   * 一轮：回调链 [A, B]，B.afterCall 阻塞在 latch 上；主线程在"after 已开始"时并发摘链，
   * 再放行 B。after 逆序执行，所以期望 B 先于 A，且两者都恰好一次。
   *
   * @param removeSingle true=unHook(A)（B 留在链上，索引前移）；false=unHook()（整链清空）
   */
  private static void runCase(boolean removeSingle) throws Exception {
    final Method m = DynamicHookUnhookRaceTest.class.getDeclaredMethod("target", int.class);
    final CountDownLatch inAfterB = new CountDownLatch(1);
    final CountDownLatch releaseB = new CountDownLatch(1);
    final AtomicInteger afterA = new AtomicInteger();
    final AtomicInteger afterB = new AtomicInteger();
    final AtomicReference<Throwable> callerError = new AtomicReference<>();

    MethodHookCallback a = new MethodHookCallback() {
      @Override
      public void afterCall(CallFrame frame) {
        afterA.incrementAndGet();
      }
    };
    MethodHookCallback b = new MethodHookCallback() {
      @Override
      public void afterCall(CallFrame frame) {
        afterB.incrementAndGet();
        inAfterB.countDown();
        try {
          if (!releaseB.await(10, TimeUnit.SECONDS))
            throw new IllegalStateException("afterCall B not released");
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          throw new IllegalStateException("afterCall B interrupted", e);
        }
      }
    };

    MethodCallHook hook = Albatross.hookMethod(m, a);
    try {
      check(hook != null, "hookMethod returned null");
      hook.addHook(b);

      Thread caller = new Thread(() -> {
        try {
          target(7);
        } catch (Throwable t) {
          callerError.set(t); // 修复前这里会收到 AIOOBE；不要让测试进程直接死掉
        }
      }, "dyn-unhook-race-caller");
      caller.start();
      check(inAfterB.await(10, TimeUnit.SECONDS), "caller never entered afterCall");

      // 在途 after 链正在执行 B，此刻并发摘链必须只影响后续调用
      if (removeSingle)
        check(hook.unHook(a), "unHook(a) failed");
      else
        hook.unHook();

      releaseB.countDown();
      caller.join(10_000);
      check(!caller.isAlive(), "caller thread did not finish");
      check(callerError.get() == null, "caller threw " + callerError.get());

      // before 跑过的回调，after 必须恰好跑一次（修复前：removed 的 A 丢失 / B 被重跑）
      check(afterB.get() == 1, "afterCall(B) ran " + afterB.get() + " times");
      check(afterA.get() == 1, "afterCall(A) ran " + afterA.get() + " times"
          + (removeSingle ? " (single unhook)" : " (unhook all)"));
    } finally {
      releaseB.countDown();
      hook.unHook();
    }
  }

  public static void test() {
    TestRunner.run("unhookSingleDuringAfter", () -> runCase(true));
    TestRunner.run("unhookAllDuringAfter", () -> runCase(false));
  }
}
