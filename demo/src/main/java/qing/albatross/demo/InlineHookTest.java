package qing.albatross.demo;

import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicInteger;

import qing.albatross.annotation.ExecutionOption;
import qing.albatross.annotation.MethodHook;
import qing.albatross.annotation.TargetClass;
import qing.albatross.core.Albatross;

/**
 * 内联防护回归：装钩之前靶方法已经被内联进调用方的编译代码里，装钩之后必须仍然被 hook 命中。
 *
 * <p>这是 AOT/JIT 内联副本的最小可复现形态。ART 没有任何运行期 API 能撤销已经写进编译产物里的
 * 内联：{@code Instrumentation::Deoptimize} 只把目标方法自己的 entry 换成解释桥，它的栈遍历
 * 显式跳过 inlined frame（A34 art/runtime/instrumentation.cc:91-94）；{@code DeoptimizeEverything}
 * 是进程级的。唯一的杠杆是把**调用方** decompile 回解释器，也就是
 * {@link Albatross#preventMethodInlining} 做的"调用方发现 + decompileMethod"。
 *
 * <p>用例自带阴性对照，避免靶方法恰好没被内联时假绿：先用 {@code setInlineMaxCodeUnits(0)}
 * 关掉防护装钩并调用对照组 {@code Ctl}，若这时就命中 hook，说明这台设备/这版 JIT 根本没内联，
 * 用例按 skip 上报；只有确认"内联副本确实存在、hook 被绕过"之后，才断言开启防护能修好它。
 *
 * <p>需要 JIT（{@code -Xint} 关闭）。
 * <b>只有 java lane（--jit）有区分力</b>：debug APK 是 java-debuggable，ART 在这种进程里
 * 整体关闭内联，阴性对照会走 skip 分支；见 {@link InlineTestSupport}。
 * <p>ART 侧的依据见代码注释里引用的 AOSP 源码位置。
 */
public class InlineHookTest {

  static final AtomicInteger hookHits = new AtomicInteger();

  /** 靶子：3 个 code unit 左右的静态方法，JIT 一定会考虑内联它。 */
  static class Callee {
    static int value(int x) {
      return x + 1;
    }
  }

  /** 对照组：装钩前编译好，装钩后不做调用方发现 —— 用来证明内联副本真的存在。 */
  static class Ctl {
    static int call(int x) {
      return Callee.value(x) * 2 + 1;
    }
  }

  /** 实验组：装钩后走 preventMethodInlining，必须被 decompile 掉。 */
  static class Exp {
    static int call(int x) {
      return Callee.value(x) * 3 + 2;
    }
  }

  @TargetClass(Callee.class)
  static class CalleeHook {
    @MethodHook(isStatic = true)
    static int value(int x) {
      hookHits.incrementAndGet();
      return x + 1000;
    }
  }

  public static void test() {
    if (!InlineTestSupport.jitAvailable()) {
      throw TestRunner.skip("JIT 未开启（解释执行 / -Xint）：在启用 JIT 的宿主或设备上跑本类");
    }
    TestRunner.run("inlinedCallerIsDecompiled", () -> {
      Method callee = Callee.class.getDeclaredMethod("value", int.class);
      Method ctl = Ctl.class.getDeclaredMethod("call", int.class);
      Method exp = Exp.class.getDeclaredMethod("call", int.class);

      // 1) 在靶方法尚未被 hook 时先把两个调用方编译好，JIT 会把 value() 内联进去。
      //    先各执行一次 —— 刚链接的类里静态方法 entry 还是 resolution stub，编不了。
      InlineTestSupport.check(
          InlineTestSupport.warmDecompileCompile(ctl, () -> Ctl.call(0), ExecutionOption.JIT_OPTIMIZED),
          "对照组 Ctl.call 编不上：" + InlineTestSupport.describe(ctl));
      InlineTestSupport.check(
          InlineTestSupport.warmDecompileCompile(exp, () -> Exp.call(0), ExecutionOption.JIT_OPTIMIZED),
          "实验组 Exp.call 编不上：" + InlineTestSupport.describe(exp));

      // 2) 关掉防护装钩：模拟"hook 之前内联副本已经存在"
      int r = InlineTestSupport.hookWithoutInlinePrevent(CalleeHook.class);
      InlineTestSupport.check(r > 0, "hookClass -> " + r);
      try {
        // 3) 阴性对照：Ctl 仍带内联副本，hook 应该被绕过
        hookHits.set(0);
        int ctlResult = Ctl.call(1);
        if (hookHits.get() != 0) {
          throw TestRunner.skip("没有形成内联副本（hook 仍命中，ctl=" + ctlResult
              + "，gate=" + Albatross.getJitInlineGate() + "）" + InlineTestSupport.DEBUGGABLE_HINT);
        }
        InlineTestSupport.check(ctlResult == 5, "对照组的原实现结果不对: " + ctlResult);
        InlineTestSupport.check(Albatross.isCompiled(ctl), "阴性对照不成立：Ctl.call 已经不是编译态");

        // 4) 正式触发防护：入队 + transactionEnd 排空
        int[] report = InlineTestSupport.runInlinePrevent(callee);
        InlineTestSupport.check(report[0] > 0, "一个调用方都没发现（dex 枚举口径失效？）");
        InlineTestSupport.check(report[1] > 0, "没有调用方入队");
        InlineTestSupport.check(!Albatross.isCompiled(exp),
            "Exp.call 仍是编译态，preventMethodInlining 没把它 decompile 掉：" + InlineTestSupport.describe(exp));

        // 5) 内联副本必须已经被消除：hook 命中，且返回值来自 hook
        hookHits.set(0);
        int expResult = Exp.call(1);
        InlineTestSupport.check(hookHits.get() == 1,
            "Exp.call 里的内联副本没被消除：hook 命中 " + hookHits.get() + " 次（期望 1）");
        InlineTestSupport.check(expResult == 1001 * 3 + 2, "hook 后的返回值不对: " + expResult);
        Albatross.log("InlineHookTest ok: ctl=" + ctlResult + " exp=" + expResult
            + " found=" + report[0] + " queued=" + report[1]);
      } finally {
        Albatross.unhookClass(CalleeHook.class);
      }
    });
  }
}
