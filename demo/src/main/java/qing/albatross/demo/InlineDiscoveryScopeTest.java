package qing.albatross.demo;

import java.lang.reflect.Method;

import qing.albatross.annotation.ExecutionOption;
import qing.albatross.core.Albatross;

/**
 * 调用方发现范围回归：boot 类方法、以及**被别的类调用的 app 实例方法**，装钩时都必须能发现调用方。
 *
 * <p>旧实现的口径是"只有 app 的 static/final 方法才全量扫 dex，其它一律只扫声明类"，于是：
 * <ul>
 *   <li>hook 系统方法（{@code SystemClock.uptimeMillis} 一类）时声明类是 boot 类，它自己没有
 *       classloader，只扫声明类 ⇒ **app 侧调用方一个都找不到**；而 app 的 AOT/JIT 代码恰恰最容易
 *       把这些小方法内联进去，这是 AOT 场景最贵的漏。</li>
 *   <li>hook 一个 app 实例方法（非 static/final）时也只扫声明类 ⇒ 别的类里的
 *       {@code invoke-virtual} 全部漏掉。</li>
 * </ul>
 * 本用例不需要"真的内联"：只要求调用方先被编译，然后断言 preventMethodInlining 能发现它并把
 * 它 decompile 掉 —— 这是纯发现链路的确定性判据。
 */
public class InlineDiscoveryScopeTest {

  static class VSub {
    int f() {
      return 7;
    }
  }

  /** 别的类里的 invoke-virtual：声明类扫描看不到 */
  static class VCaller {
    static int call(VSub s) {
      return s.f() + 1;
    }
  }

  /** app 侧对 boot 类方法的调用 */
  static class BootCaller {
    static long call() {
      return android.os.SystemClock.uptimeMillis();
    }
  }

  public static void test() {
    if (!InlineTestSupport.jitAvailable()) {
      throw TestRunner.skip("JIT 未开启（解释执行 / -Xint）：在启用 JIT 的宿主或设备上跑本类");
    }
    TestRunner.run("appVirtualCallerFound", () -> {
      Method target = VSub.class.getDeclaredMethod("f");
      Method caller = VCaller.class.getDeclaredMethod("call", VSub.class);
      InlineTestSupport.check(InlineTestSupport.warmDecompileCompile(caller, () -> VCaller.call(new VSub()),
              ExecutionOption.JIT_OPTIMIZED), "调用方编不上：" + InlineTestSupport.describe(caller));
      int[] report = InlineTestSupport.runInlinePrevent(target);
      InlineTestSupport.check(report[0] > 0,
          "别的类里的 invoke-virtual 一个都没发现（app 实例方法的发现范围只到声明类？）");
      InlineTestSupport.check(!Albatross.isCompiled(caller),
          "VCaller.call 仍是编译态：" + InlineTestSupport.describe(caller));
    });

    TestRunner.run("bootClassTargetFindsAppCallers", () -> {
      Method target = android.os.SystemClock.class.getDeclaredMethod("uptimeMillis");
      Method caller = BootCaller.class.getDeclaredMethod("call");
      InlineTestSupport.check(InlineTestSupport.warmDecompileCompile(caller, BootCaller::call,
              ExecutionOption.JIT_OPTIMIZED), "调用方编不上：" + InlineTestSupport.describe(caller));
      int[] report = InlineTestSupport.runInlinePrevent(target);
      InlineTestSupport.check(report[0] > 0,
          "boot 类方法在 app 侧的调用方一个都没发现（声明类是 boot 类时要扫 app 的 classloader）");
      InlineTestSupport.check(!Albatross.isCompiled(caller),
          "BootCaller.call 仍是编译态：" + InlineTestSupport.describe(caller));
      Albatross.log("InlineDiscoveryScopeTest boot target found=" + report[0]);
    });
  }
}
