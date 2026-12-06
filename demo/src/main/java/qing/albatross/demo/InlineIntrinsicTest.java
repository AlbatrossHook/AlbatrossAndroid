package qing.albatross.demo;

import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicInteger;

import qing.albatross.annotation.ExecutionOption;
import qing.albatross.annotation.MethodHook;
import qing.albatross.annotation.TargetClass;
import qing.albatross.core.Albatross;

/**
 * intrinsic 方法的内联防护回归。
 *
 * <p>ART 对 {@code Integer.reverse(int)} 这类方法是 **intrinsic**：调用点在编译器里根本不会被
 * 当成普通方法调用 —— normal invoke 在 sharpening 阶段就被换成带 intrinsic id 的 HInvoke，
 * 再由后端展开成几条指令（A34 {@code art/runtime/intrinsics_list.h:98} 的
 * {@code IntegerReverse}，见 {@code art/compiler/optimizing/intrinsics*.cc}）。所以：
 *
 * <ul>
 *   <li>装钩之前编译好的调用方里，内联/intrinsic 展开的副本一样绕过 hook —— 和普通内联副本
 *       是同一类问题，只能靠 decompile 调用方解决；</li>
 *   <li>而且 intrinsic 比普通内联更隐蔽：{@code kAccIntrinsicBits} 与
 *       {@code kAccCompileDontBother} 位重叠（A34 {@code art/libdexfile/dex/modifiers.h}），
 *       {@code IsCompilable()} 对 intrinsic 恒返 true，JIT 的 {@code TryBuildAndInline} 顶部
 *       还有 intrinsic 特判直接 return true。不先 {@code SetNotIntrinsic()} 摘掉 intrinsic
 *       身份，内联门槛整条失效。</li>
 * </ul>
 *
 * <p>靶子选 {@code Integer.reverse}（而不是 {@code Math.abs}/{@code String.length}）是因为它在
 * framework/app 里几乎不被调用：装钩窗口内全局换掉返回值不会污染测试进程里的系统代码。
 *
 * <p>自带阴性对照（同 {@link InlineHookTest}）：先关防护装钩，若这时 hook 就命中，说明这版 ART
 * 没把它当 intrinsic（或 JIT 没展开），用例 skip 而不是假装通过。
 *
 * <p>需要 JIT（APK 广播链路默认开；免 APK 的 java lane 要加 {@code --jit}）。
 */
public class InlineIntrinsicTest {

  static final AtomicInteger hookHits = new AtomicInteger();

  /** 3 code unit 级别的静态 intrinsic 调用，JIT 一定会按 intrinsic 展开。 */
  static class Ctl {
    static int call(int x) {
      return Integer.reverse(x) + 7;
    }
  }

  static class Exp {
    static int call(int x) {
      return Integer.reverse(x) + 8;
    }
  }

  @TargetClass(Integer.class)
  static class IntegerHook {
    @MethodHook(isStatic = true)
    static int reverse(int i) {
      hookHits.incrementAndGet();
      return i + 100000;
    }
  }

  public static void test() {
    TestRunner.run("intrinsicCallerIsDecompiled", () -> {
      Method reverse = Integer.class.getDeclaredMethod("reverse", int.class);
      Method ctl = Ctl.class.getDeclaredMethod("call", int.class);
      Method exp = Exp.class.getDeclaredMethod("call", int.class);
      final int x = 0x01020304;

      // 先执行一次：完成方法解析（entry 从 resolution trampoline 走到真正的入口）
      int baseline = Ctl.call(x);
      InlineTestSupport.check(Exp.call(x) == baseline + 1,
          "Ctl/Exp 的原实现口径不一致: " + baseline + " vs " + Exp.call(x));

      if (!InlineTestSupport.jitAvailable())
        throw TestRunner.skip("JIT 不可用（-Xint 宿主不会展开 intrinsic）");
      if (!InlineTestSupport.compileWithRetry(ctl, ExecutionOption.JIT_OPTIMIZED)
          || !InlineTestSupport.compileWithRetry(exp, ExecutionOption.JIT_OPTIMIZED))
        throw TestRunner.skip("调用方编译不出来：ctl="
            + InlineTestSupport.kindName(Albatross.getMethodEntryKind(ctl)) + " exp="
            + InlineTestSupport.kindName(Albatross.getMethodEntryKind(exp)) + "）");

      // 1) 关防护装钩：已编译调用方里的 intrinsic 展开应该让 hook 被绕过
      int r = InlineTestSupport.hookWithoutInlinePrevent(IntegerHook.class);
      InlineTestSupport.check(r > 0, "hookClass(Integer.reverse) -> " + r);
      try {
        hookHits.set(0);
        int ctlResult = Ctl.call(x);
        if (hookHits.get() != 0)
          throw TestRunner.skip("这版 ART 没有把 Integer.reverse 当 intrinsic（hook 仍命中，"
              + "ctl=" + ctlResult + "），用例没有区分力");
        InlineTestSupport.check(ctlResult == baseline,
            "阴性对照被改坏了: " + ctlResult + " != " + baseline);

        // 2) 触发防护：调用方必须被 decompile（intrinsic 展开副本随之消失）
        int[] report = InlineTestSupport.runInlinePrevent(reverse);
        InlineTestSupport.check(report[0] > 0, "一个 intrinsic 调用方都没发现（dex 枚举口径失效？）");
        int expKindAfter = Albatross.getMethodEntryKind(exp);
        InlineTestSupport.check(expKindAfter != Albatross.ENTRY_JIT,
            "Exp.call 仍是 JIT entry，调用方没被 decompile：" + InlineTestSupport.describe(exp));

        // 3) intrinsic 展开的副本必须已经不存在
        hookHits.set(0);
        int expResult = Exp.call(x);
        InlineTestSupport.check(hookHits.get() == 1,
            "intrinsic 调用点没被消除：hook 命中 " + hookHits.get() + " 次（期望 1）");
        InlineTestSupport.check(expResult == x + 100000 + 8,
            "hook 后的返回值不对: " + expResult);
        Albatross.log("InlineIntrinsicTest ok: x=" + x + " baseline=" + baseline
            + " exp=" + expResult + " expEntryAfter=" + InlineTestSupport.kindName(expKindAfter)
            + " found=" + report[0] + " queued=" + report[1]);
      } finally {
        Albatross.unhookClass(IntegerHook.class);
      }

      // 4) unhook 之后方法语义必须还是原样（un-intrinsic 是永久的，不能把 Java 体也改坏）
      hookHits.set(0);
      InlineTestSupport.check(Integer.reverse(1) == 0x80000000,
          "unhook 后 Integer.reverse(1) 不对: " + Integer.reverse(1));
      InlineTestSupport.check(hookHits.get() == 0, "unhook 后 hook 仍在被调用");
    });
  }
}
