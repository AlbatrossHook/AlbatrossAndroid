package qing.albatross.demo;

import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicInteger;

import qing.albatross.annotation.ExecutionOption;
import qing.albatross.core.Albatross;
import qing.albatross.core.CallFrame;
import qing.albatross.core.MethodCallHook;
import qing.albatross.core.MethodHookCallback;

/**
 * 动态 hook（{@code Albatross.hookMethod}）的内联防护回归：装钩后调用方必须被 decompile。
 *
 * <p>钉的是 "preventMethodInlining 只入队、没人排空" 这个缺陷：{@code toDecompileMethod} 只在
 * {@code transactionEnd} 里 drain，而 hookMethod 过去是在自己的 transactionEnd **之后**才调
 * preventMethodInlining，条目会一直躺到下一次别的 hook 安装 —— 动态 hook 的内联防护实际上
 * 永远不生效（调用方里的内联副本继续绕过 hook，而且不报错）。
 *
 * <p>有区分力的链路是 JIT 开启的宿主（debug APK 是 java-debuggable，
 * ART 关闭内联，见 {@link InlineTestSupport}）。
 */
public class DynamicInlinePreventTest {

  static final AtomicInteger hits = new AtomicInteger();

  static class Callee {
    static int value(int x) {
      return x + 4;
    }
  }

  static class Caller {
    static int call(int x) {
      return Callee.value(x) * 2 + 3;
    }
  }

  public static void test() {
    if (!InlineTestSupport.jitAvailable()) {
      throw TestRunner.skip("JIT 未开启（解释执行 / -Xint）：在启用 JIT 的宿主或设备上跑本类");
    }
    TestRunner.run("dynamicHookDecompilesCaller", () -> {
      Method callee = Callee.class.getDeclaredMethod("value", int.class);
      Method caller = Caller.class.getDeclaredMethod("call", int.class);
      InlineTestSupport.check(
          InlineTestSupport.warmDecompileCompile(caller, () -> Caller.call(0), ExecutionOption.JIT_OPTIMIZED),
          "调用方编不上，测不到内联：" + InlineTestSupport.describe(caller));
      InlineTestSupport.check(Albatross.isCompiled(caller), "调用方不在编译态，前置不成立");

      MethodCallHook hook = Albatross.hookMethod(callee, new MethodHookCallback() {
        @Override
        public boolean beforeCall(CallFrame frame) {
          hits.incrementAndGet();
          return true;
        }
      });
      InlineTestSupport.check(hook != null, "hookMethod 返回 null");
      try {
        // 直接回归 drain 缺陷：装钩返回时调用方就该已经被 decompile 掉
        InlineTestSupport.check(!Albatross.isCompiled(caller),
            "动态 hook 之后调用方仍是编译态（preventMethodInlining 入队但没排空）："
                + InlineTestSupport.describe(caller));
        hits.set(0);
        int v = Caller.call(1);
        InlineTestSupport.check(hits.get() == 1,
            "调用方里的内联副本没被消除：hook 命中 " + hits.get() + " 次（期望 1）");
        InlineTestSupport.check(v == 13, "返回值不对: " + v);
      } finally {
        hook.unHook();
      }
    });
  }
}
