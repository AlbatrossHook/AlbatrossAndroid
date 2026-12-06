package qing.albatross.demo;

import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicInteger;

import qing.albatross.annotation.ExecutionOption;
import qing.albatross.annotation.MethodHook;
import qing.albatross.annotation.TargetClass;
import qing.albatross.core.Albatross;

/**
 * 异步调用方发现回归：{@link Albatross#setInlinePreventAsync(boolean)} 打开后，装钩立即返回、
 * 发现与 decompile 在后台线程完成，{@link Albatross#flushInlinePrevent()} 之后调用方的内联副本
 * 必须已经被撤销（hook 命中）。
 *
 * <p>为什么需要异步：launch/attach 期间 hook 装在主线程上，"把 app 里所有含调用点的类加载起来
 * 再 decompile"在大 app 上是秒级×几十个靶，同步做会把 app agent 的 init RPC 拖超时。异步只推迟
 * "撤销装钩前已存在的内联副本"，装钩本身与"未来的内联被挡住"都还是同步的。
 *
 * <p>需要 JIT（只有 java lane {@code --jit} 有区分力），见 {@link InlineTestSupport}。
 */
public class InlineAsyncPreventTest {

  static final AtomicInteger hookHits = new AtomicInteger();

  static class Callee {
    static int value(int x) {
      return x + 1;
    }
  }

  static class Caller {
    static int call(int x) {
      return Callee.value(x) * 5 + 3;
    }
  }

  @TargetClass(Callee.class)
  static class CalleeHook {
    @MethodHook(isStatic = true)
    static int value(int x) {
      hookHits.incrementAndGet();
      return x + 2000;
    }
  }

  public static void test() {
    if (!InlineTestSupport.jitAvailable()) {
      throw TestRunner.skip("JIT 未开启（-Xint 宿主）：用 JIT 宿主 跑本类");
    }
    TestRunner.run("asyncDiscoveryDecompilesCaller", () -> {
      Method caller = Caller.class.getDeclaredMethod("call", int.class);
      InlineTestSupport.check(
          InlineTestSupport.warmDecompileCompile(caller, () -> Caller.call(0), ExecutionOption.JIT_OPTIMIZED),
          "调用方编不上：" + InlineTestSupport.describe(caller));
      InlineTestSupport.check(Albatross.isCompiled(caller), "前置条件不成立：Caller.call 不是编译态");
      Albatross.setInlinePreventAsync(true);
      try {
        int r = Albatross.hookClass(CalleeHook.class);
        InlineTestSupport.check(r > 0, "hookClass -> " + r);
        // 装钩本身是同步的：此刻（还没 flush）直接调靶方法就应该命中 hook。
        // 异步只推迟"撤销装钩前已存在的内联副本"，不推迟装钩。
        hookHits.set(0);
        int direct = Callee.value(1);
        InlineTestSupport.check(hookHits.get() == 1,
            "装钩没有同步生效（异步模式下 entry 应该已经换掉）：命中 " + hookHits.get() + " 次");
        InlineTestSupport.check(direct == 2001, "直接调用没有走 hook: " + direct);
        Albatross.flushInlinePrevent();
        InlineTestSupport.check(!Albatross.isCompiled(caller),
            "异步发现之后调用方仍是编译态（worker 没跑/没 decompile）：" + InlineTestSupport.describe(caller));
        hookHits.set(0);
        int result = Caller.call(1);
        InlineTestSupport.check(hookHits.get() == 1,
            "Caller.call 里的内联副本没被消除：hook 命中 " + hookHits.get() + " 次（期望 1）");
        InlineTestSupport.check(result == 2001 * 5 + 3, "hook 后的返回值不对: " + result);
        Albatross.log("InlineAsyncPreventTest ok: result=" + result);
      } finally {
        // 摘钩后队列里可能还有残留 target：flush 必须能正常排空、不抛异常/不崩
        Albatross.unhookClass(CalleeHook.class);
        try {
          Albatross.flushInlinePrevent();
        } catch (Throwable t) {
          Albatross.log("flushInlinePrevent after unhook failed: " + t);
          throw new AssertionError("摘钩后 flush 抛异常: " + t);
        }
        Albatross.setInlinePreventAsync(false);
      }
    });

    /* worker 生命周期：空闲超时后自行退出（不留常驻线程——反检测下常驻线程本身是特征），
     * 下一次入队时按需重启。超时字段是 private static volatile，这里用反射临时调小。 */
    TestRunner.run("workerExitsWhenIdleAndRestarts", () -> {
      java.lang.reflect.Field timeoutField = Albatross.class.getDeclaredField("inlinePreventIdleTimeoutMs");
      timeoutField.setAccessible(true);
      java.lang.reflect.Field workerField = Albatross.class.getDeclaredField("inlinePreventWorker");
      workerField.setAccessible(true);
      long oldTimeout = timeoutField.getLong(null);
      boolean oldAsync = Albatross.isInlinePreventAsync();
      Method callee = Callee.class.getDeclaredMethod("value", int.class);
      try {
        timeoutField.setLong(null, 200);
        Albatross.setInlinePreventAsync(true);
        InlineTestSupport.check(workerField.get(null) != null, "开启 async 后 worker 没起来");
        /* 超时值是在每次 `poll(timeout)` 时读的，已经在阻塞中的那次 poll 不受影响（生产里这个
         * 常量不会在运行期改，只有本用例会）。所以先喂一项让它处理完、重新进入 poll，新的
         * 200ms 超时才生效。 */
        InlineTestSupport.check(Albatross.preventMethodInlining(callee) != null,
            "preventMethodInlining 返回 null");
        Albatross.flushInlinePrevent();
        Thread.sleep(900);   // 空闲 > 200ms
        InlineTestSupport.check(workerField.get(null) == null,
            "空闲超时后 worker 没有退出（常驻线程 = 检测面）：" + workerField.get(null));
        int[] report = Albatross.preventMethodInlining(callee);   // async → 只入队
        InlineTestSupport.check(report != null, "preventMethodInlining 返回 null");
        InlineTestSupport.check(workerField.get(null) != null, "入队后 worker 没有按需重启");
        Albatross.flushInlinePrevent();
        Albatross.log("InlineAsyncPreventTest worker lifecycle ok");
      } finally {
        timeoutField.setLong(null, oldTimeout);
        Albatross.setInlinePreventAsync(oldAsync);
        try {
          Albatross.flushInlinePrevent();
        } catch (Throwable ignore) {
        }
      }
    });
    /* 线程级覆盖（runWithAsyncInlinePrevent）：插件生命周期回调装钩必须走异步，否则会持着
     * 插件锁做同步全 app 发现，把主线程拖成 ANR。这里用
     * preventMethodInlining 的返回值区分分支（异步恒为 {0,0}，同步返回 {found,queued}），
     * 并断言作用域结束后全局开关没有被改动。 */
    TestRunner.run("threadLocalAsyncScope", () -> {
      Method callee = Callee.class.getDeclaredMethod("value", int.class);
      boolean oldAsync = Albatross.isInlinePreventAsync();
      Albatross.setInlinePreventAsync(false);
      try {
        int[] sync = Albatross.preventMethodInlining(callee);
        InlineTestSupport.check(sync != null && sync[0] > 0,
            "同步基线不成立（Caller.call 里有调用点，应返回 found>0）："
                + (sync == null ? "null" : "found=" + sync[0]));
        int[] scoped = new int[1];
        Albatross.runWithAsyncInlinePrevent(() -> {
          int[] report = Albatross.preventMethodInlining(callee);
          scoped[0] = report == null ? -1 : report[0];
        });
        InlineTestSupport.check(scoped[0] == 0 && !Albatross.isInlinePreventAsync(),
            "线程级覆盖没生效或泄漏到全局：scopedFound=" + scoped[0]
                + " globalAsync=" + Albatross.isInlinePreventAsync());
        Albatross.flushInlinePrevent();
        Albatross.log("InlineAsyncPreventTest thread-local scope ok");
      } finally {
        Albatross.setInlinePreventAsync(oldAsync);
        try {
          Albatross.flushInlinePrevent();
        } catch (Throwable ignore) {
        }
      }
    });
  }
}
