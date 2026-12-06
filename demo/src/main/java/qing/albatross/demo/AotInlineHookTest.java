package qing.albatross.demo;

import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicInteger;

import qing.albatross.annotation.MethodHook;
import qing.albatross.annotation.TargetClass;
import qing.albatross.core.Albatross;

/**
 * 真 AOT 内联回归：调用方必须是 **AOT 代码**（oat 里已经写死了内联副本）时，装钩仍要命中。
 *
 * <p>与 {@link InlineHookTest}（JIT optimized 预编译来模拟）同形，区别是本类要求调用方真的落在
 * AOT 代码上：用例先断言 {@code getMethodEntryKind(caller) == ENTRY_AOT}，不是 AOT 就 skip。
 * 让 app 拿到 AOT 代码需要**非 debuggable** 的包 + 设备侧 AOT 编译（正常安装是
 * speed-profile + 无 profile，app 类拿不到任何 AOT 代码；debug 包是 java-debuggable，
 * ART 对它连 app 的 AOT 代码都不用）：
 *
 * <pre>
 *   script/APK 测试链路 &lt;serial&gt; --apk-build-type aot --aot AotInlineHookTest
 * </pre>
 *
 * <p>判据（装钩后）：调用方不再是 AOT entry、hook 命中。
 */
public class AotInlineHookTest {

  static final AtomicInteger hookHits = new AtomicInteger();

  static class Callee {
    static int value(int x) {
      return x + 2;
    }
  }

  static class Ctl {
    static int call(int x) {
      return Callee.value(x) * 2 + 1;
    }
  }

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
      return x + 5000;
    }
  }

  public static void test() {
    TestRunner.run("aotInlinedCallerIsDecompiled", () -> {
      Method callee = Callee.class.getDeclaredMethod("value", int.class);
      Method ctl = Ctl.class.getDeclaredMethod("call", int.class);
      Method exp = Exp.class.getDeclaredMethod("call", int.class);

      /* 先各执行一次再读 entry kind：刚链接的静态方法 entry 还是 per-method resolution
       * trampoline（ENTRY_RESOLUTION），ART 要等第一次调用才把它解析到 oat 代码。不 warm
       * 会把"还没解析"误读成"没有 AOT 代码"。 */
      Ctl.call(1);
      Exp.call(1);

      /* 框架自己的类被 AOT 编译时，镜像字段（@FieldRef）的偏移改写对 AOT 代码无效 —— 调用方
       * 发现这一层在 embedded + pm compile 的形态里整体不可用（见 Albatross.isFrameworkAot）。
       * 真 AOT 验证只能走注入链路：目标 app 非 debuggable 且 AOT 编译，框架从运行期加载的
       * agent dex 里跑。 */
      if (Albatross.isFrameworkAot())
        throw TestRunner.skip("框架自身的类被 AOT 编译（embedded demo + pm compile）：镜像字段偏移"
            + "对 AOT 代码无效，调用方发现不可用；AOT 内联验证要走注入链路（agent dex 不进 dex2oat）");

      int ctlKind = Albatross.getMethodEntryKind(ctl);
      int expKind = Albatross.getMethodEntryKind(exp);
      if (ctlKind != Albatross.ENTRY_AOT || expKind != Albatross.ENTRY_AOT) {
        throw TestRunner.skip("调用方没有 AOT 代码（ctl=" + InlineTestSupport.kindName(ctlKind)
            + " exp=" + InlineTestSupport.kindName(expKind) + "）：需要非 debuggable 的构建"
            + "（APK 测试链路 --apk-build-type aot）+ --aot（pm compile）；"
            + "debug APK 是 java-debuggable（ART 既不用 app 的 AOT 代码也不内联），"
            + "免 APK 的宿主 JVM 同样没有 app 的 oat 代码 —— 两种形态都只能 skip");
      }

      // 1) 关掉防护装钩：AOT 代码里的内联副本应该让 hook 被绕过
      int r = InlineTestSupport.hookWithoutInlinePrevent(CalleeHook.class);
      InlineTestSupport.check(r > 0, "hookClass -> " + r);
      try {
        hookHits.set(0);
        int ctlResult = Ctl.call(1);
        if (hookHits.get() != 0) {
          throw TestRunner.skip("dex2oat 没有把靶方法内联进调用方（hook 仍命中，ctl=" + ctlResult + "）");
        }
        InlineTestSupport.check(ctlResult == (1 + 2) * 2 + 1, "对照组的原实现结果不对: " + ctlResult);

        // 2) 触发防护：AOT 调用方必须被 decompile 回解释器
        int[] report = InlineTestSupport.runInlinePrevent(callee);
        InlineTestSupport.check(report[0] > 0, "一个 AOT 调用方都没发现（dex 枚举口径失效？）");
        int expKindAfter = Albatross.getMethodEntryKind(exp);
        InlineTestSupport.check(expKindAfter != Albatross.ENTRY_AOT,
            "Exp.call 仍是 AOT entry，AOT 调用方没被 decompile：" + InlineTestSupport.describe(exp));

        // 3) 内联副本必须已经被消除
        hookHits.set(0);
        int expResult = Exp.call(1);
        InlineTestSupport.check(hookHits.get() == 1,
            "AOT 调用方里的内联副本没被消除：hook 命中 " + hookHits.get() + " 次（期望 1）");
        InlineTestSupport.check(expResult == 5001 * 3 + 2, "hook 后的返回值不对: " + expResult);
        Albatross.log("AotInlineHookTest ok: ctl=" + ctlResult + " exp=" + expResult
            + " expEntryAfter=" + InlineTestSupport.kindName(expKindAfter)
            + " found=" + report[0] + " queued=" + report[1]);
      } finally {
        Albatross.unhookClass(CalleeHook.class);
      }
    });
  }
}
