package qing.albatross.demo;

import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicInteger;

import qing.albatross.annotation.ExecutionOption;
import qing.albatross.annotation.MethodHook;
import qing.albatross.annotation.TargetClass;
import qing.albatross.core.Albatross;

/**
 * 超类型声明引用回归：调用点写的是基类方法（dex 里的 method ref 是 {@code Base.f}），
 * 运行期目标是被 hook 的子类覆写（{@code Derived.f}），必须能找到这个调用方。
 *
 * <p>ART 一旦能证明接收者确切类型就会去虚拟化到 {@code Derived.f} 再内联（A29+ 的
 * {@code HInliner::TryDevirtualize} / TypePropagation）。而"谁调用了 Derived.f"如果只按
 * {@code Derived.f} 自己的 method ref 去 dex 里匹配，就会漏掉所有按 {@code Base.f} 写的
 * 调用点 —— 这正是 hook 一个 override 时静默失效的常见形态。修法见
 * {@code declarationRefIds}：target 自身 + 父类链 + iftable 里接口的同签名声明一起当候选引用。
 *
 * <p>同样带阴性对照：如果这版 JIT 没有去虚拟化，用例 skip 而不是假绿。
 */
public class InlineSupertypeRefTest {

  static final AtomicInteger hookHits = new AtomicInteger();

  static class Base {
    int f() {
      return 1;
    }
  }

  static class Derived extends Base {
    @Override
    int f() {
      return 2;
    }
  }

  /** dex 里这条 invoke-virtual 引用的是 Base.f，运行期是 Derived.f。 */
  static class Caller {
    static int call() {
      Base b = new Derived();
      return b.f() + 10;
    }
  }

  @TargetClass(Derived.class)
  static class DerivedHook {
    @MethodHook
    int f() {
      hookHits.incrementAndGet();
      return 200;
    }
  }

  public static void test() {
    if (!InlineTestSupport.jitAvailable()) {
      throw TestRunner.skip("JIT 未开启（解释执行 / -Xint）：在启用 JIT 的宿主或设备上跑本类");
    }
    TestRunner.run("baseTypedCallSiteFound", () -> {
      Method target = Derived.class.getDeclaredMethod("f");
      Method caller = Caller.class.getDeclaredMethod("call");

      // 1) 装钩前编译调用方：JIT 若能把接收者证明成 Derived，就会去虚拟化 + 内联
      InlineTestSupport.check(
          InlineTestSupport.warmDecompileCompile(caller, () -> Caller.call(), ExecutionOption.JIT_OPTIMIZED),
          "调用方编不上：" + InlineTestSupport.describe(caller));

      // 2) 关掉防护装钩，看内联副本是否真的形成
      int r = InlineTestSupport.hookWithoutInlinePrevent(DerivedHook.class);
      InlineTestSupport.check(r > 0, "hookClass -> " + r);
      try {
        hookHits.set(0);
        int before = Caller.call();
        if (hookHits.get() != 0) {
          throw TestRunner.skip("没有形成去虚拟化 + 内联（hook 仍命中，返回值 " + before
              + "，gate=" + Albatross.getJitInlineGate() + "）" + InlineTestSupport.DEBUGGABLE_HINT);
        }
        InlineTestSupport.check(before == 12, "对照组结果不对: " + before);

        // 3) 正式触发防护：调用点引用的是 Base.f，靠同签名声明集合才找得到
        int[] report = InlineTestSupport.runInlinePrevent(target);
        InlineTestSupport.check(report[0] > 0,
            "按 Base.f 写的调用点一个都没发现（超类型声明扩展没生效，target=" + InlineTestSupport.describe(target) + "）");
        InlineTestSupport.check(!Albatross.isCompiled(caller),
            "Caller.call 仍是编译态，超类型引用的调用方没被 decompile：" + InlineTestSupport.describe(caller));

        hookHits.set(0);
        int after = Caller.call();
        InlineTestSupport.check(hookHits.get() == 1,
            "Base.f 调用点里的内联副本没被消除：hook 命中 " + hookHits.get() + " 次（期望 1）");
        InlineTestSupport.check(after == 210, "hook 后的返回值不对: " + after);
        Albatross.log("InlineSupertypeRefTest ok: before=" + before + " after=" + after
            + " found=" + report[0]);
      } finally {
        Albatross.unhookClass(DerivedHook.class);
      }
    });
  }
}
