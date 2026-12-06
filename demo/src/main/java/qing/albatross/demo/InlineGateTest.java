package qing.albatross.demo;

import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicInteger;

import qing.albatross.annotation.ExecutionOption;
import qing.albatross.annotation.MethodHook;
import qing.albatross.annotation.TargetClass;
import qing.albatross.core.Albatross;

/**
 * 编译期内联门槛回归：**先装钩、再编译调用方**，靶子不能被内联进去。
 *
 * <p>这条测的是"未来"的编译，与 {@link InlineHookTest}（过去已经形成的副本）互补。门槛有三层，
 * 任何一层在某个 ART 版本上失效，本用例会直接红：
 * <ul>
 *   <li>A34+：{@code HInliner::IsInliningAllowed → ArtMethod::IsCompilable()} 看
 *       {@code kAccCompileDontBother} 直接拒绝（art/compiler/optimizing/inliner.cc）；</li>
 *   <li>≤33：同一判据 + 我们装的 {@code HInliner::TryBuildAndInline(Helper)} 钩子；</li>
 *   <li>A25：{@code Inliner::IsCompilable} 只打日志、不返回 false，只有钩子有效。</li>
 * </ul>
 * 另外 intrinsic 方法与 {@code kAccCompileDontBother} 位重叠（A34 modifiers.h:128-131），
 * 装钩前必须先摘 intrinsic 身份，否则 {@code IsCompilable()} 恒返 true。
 *
 * <p>失败时把 {@code getJitInlineGate()} 的位图打进消息：0 表示一层都没解析到。
 * <p>ART 侧的依据见代码注释里引用的 AOSP 源码位置。
 *
 * <p><b>区分力</b>：java-debuggable 进程里 ART 整体关闭内联（{@code HInliner::Run} 的
 * {@code graph->IsDebuggable()}），本用例会"通过"但什么也证明不了。有区分力的运行方式是
 * JIT 开启、非 {@code -Xint} 的宿主（进程内 JVM 不是 debuggable）。
 */
public class InlineGateTest {

  static final AtomicInteger hookHits = new AtomicInteger();

  static class Callee {
    static int value(int x) {
      return x + 3;
    }
  }

  static class Caller {
    static int call(int x) {
      return Callee.value(x) * 5 + 7;
    }
  }

  @TargetClass(Callee.class)
  static class CalleeHook {
    @MethodHook(isStatic = true)
    static int value(int x) {
      hookHits.incrementAndGet();
      return x + 3000;
    }
  }

  public static void test() {
    if (!InlineTestSupport.jitAvailable()) {
      throw TestRunner.skip("JIT 未开启（解释执行 / -Xint）：在启用 JIT 的宿主或设备上跑本类");
    }
    TestRunner.run("hookThenCompileCaller", () -> {
      Method caller = Caller.class.getDeclaredMethod("call", int.class);
      // 先装钩：靶子拿到 kAccCompileDontBother（+ 我们装的 inliner 钩子）
      int r = Albatross.hookClass(CalleeHook.class);
      InlineTestSupport.check(r > 0, "hookClass -> " + r);
      try {
        Albatross.decompileMethod(caller, false);
        // 先执行一次让 entry 离开 resolution stub（否则框架的 compilable() 判据直接拒绝编译）
        Caller.call(0);
        Albatross.decompileMethod(caller, false);
        InlineTestSupport.check(InlineTestSupport.compileWithRetry(caller, ExecutionOption.JIT_OPTIMIZED),
            "调用方编不上，测不到门槛：" + InlineTestSupport.describe(caller));
        hookHits.set(0);
        int v = Caller.call(1);
        InlineTestSupport.check(hookHits.get() == 1,
            "装钩之后再编译调用方，靶子又被内联了：内联门槛失效（gate=0x"
                + Integer.toHexString(Albatross.getJitInlineGate()) + "，"
                + InlineTestSupport.describe(caller) + "）");
        InlineTestSupport.check(v == 3001 * 5 + 7, "返回值不对: " + v);
        Albatross.log("InlineGateTest ok: gate=0x" + Integer.toHexString(Albatross.getJitInlineGate()));
      } finally {
        Albatross.unhookClass(CalleeHook.class);
      }
    });

    TestRunner.run("jitInlineGateVisible", () -> {
      int gate = Albatross.getJitInlineGate();
      // 不把 gate==0 当失败：A34+ 有 kAccCompileDontBother 兜底，行为正确即可（上一个子用例管）。
      // 但要让"这一版门槛只剩 flag"这件事在日志里可见。
      Albatross.log("jit inline gate bitmap = 0x" + Integer.toHexString(gate)
          + "（bit0 TryBuildAndInline / bit1 Helper / bit2 Sharpen / bit3 SharpenLoad）");
    });
  }
}
