package qing.albatross.demo;

import java.lang.reflect.Method;

import qing.albatross.annotation.ExecutionOption;
import qing.albatross.annotation.MethodHook;
import qing.albatross.annotation.TargetClass;
import qing.albatross.core.Albatross;

/**
 * 内联阈值回归：靶方法代码单元数落在 (20, 32) 之间时，装钩必须照样做调用方发现。
 *
 * <p>ART 的内联上限是 {@code CompilerOptions::kDefaultInlineMaxCodeUnits = 32}
 * （A7/A10/A14/A15/A17 一致，JIT 也显式用这个值）。框架历史上用 6（app agent 改成 20）当阈值，
 * 于是 7~32（agent 档 21~32）code unit 的靶方法根本不触发防护 —— 装钩后调用方里的内联副本原样
 * 留着，hook 静默失效。本用例的靶方法落在那个空洞里，靠"装钩后调用方必须不再是编译态"钉住它。
 *
 * <p>靶方法尺寸用 {@code Albatross.getMethodCodeSize} 实测，不靠手数；不在区间内时 skip
 * （改了这个方法体就要顺手把尺寸调回区间）。
 */
public class InlineThresholdTest {

  /** 需要 ~24 个 code unit：落在旧阈值 20 之上、ART 上限 32 之下。 */
  static class Big {
    static int value(int x) {
      int r = x + 3;
      r = (r ^ 0x5) * 7;
      r = r - 11 + (r & 0xf);
      r = r + (r >> 3) - (r & 0x7f);
      r ^= (r * 5) & 0xff;
      return r ^ 0x33;
    }
  }

  static class Caller {
    static int call(int x) {
      return Big.value(x) + 1;
    }
  }

  @TargetClass(Big.class)
  static class BigHook {
    @MethodHook(isStatic = true)
    static int value(int x) {
      return x + 2000;
    }
  }

  public static void test() {
    if (!InlineTestSupport.jitAvailable()) {
      throw TestRunner.skip("JIT 未开启（解释执行 / -Xint）：在启用 JIT 的宿主或设备上跑本类");
    }
    TestRunner.run("thresholdCoversArtInlineLimit", () -> {
      Method target = Big.class.getDeclaredMethod("value", int.class);
      Method caller = Caller.class.getDeclaredMethod("call", int.class);
      int size = Albatross.getMethodCodeSize(target);
      if (size <= 20 || size >= 32) {
        throw TestRunner.skip("靶方法 " + size + " code units 不在 (20,32) 区间，测不到阈值空洞；"
            + "请调整 Big.value 的方法体");
      }
      // 装钩前先把调用方编译好，制造"内联副本已存在"的现场
      InlineTestSupport.check(InlineTestSupport.warmDecompileCompile(caller, () -> Caller.call(0),
              ExecutionOption.JIT_OPTIMIZED),
          "调用方编不上，测不到内联：" + InlineTestSupport.describe(caller));

      // 走正常装钩路径（不关防护）：backupAndHook 自己应该发现并 decompile 调用方
      int r = Albatross.hookClass(BigHook.class);
      InlineTestSupport.check(r > 0, "hookClass -> " + r);
      try {
        InlineTestSupport.check(!Albatross.isCompiled(caller),
            "inline_max_code_units=" + Albatross.getInlineMaxCodeUnits() + "，靶方法 " + size
                + " code units：装钩没触发调用方发现，Caller.call 仍是编译态（旧阈值 20 的空洞）；"
                + InlineTestSupport.describe(caller));
        InlineTestSupport.check(Caller.call(1) == 2001 + 1, "被 decompile 之后 hook 没生效");
      } finally {
        Albatross.unhookClass(BigHook.class);
      }
    });
  }
}
