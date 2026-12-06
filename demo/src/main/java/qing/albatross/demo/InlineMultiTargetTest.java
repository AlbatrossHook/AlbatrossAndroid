package qing.albatross.demo;

import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicInteger;

import qing.albatross.annotation.ExecutionOption;
import qing.albatross.annotation.MethodHook;
import qing.albatross.annotation.TargetClass;
import qing.albatross.core.Albatross;

/**
 * 一次 {@code hookClass} 装多个靶时的调用方发现回归（doubao launch 的真实形状：
 * {@code hookClass(ActivityH)} 一次几十个 boot 靶）。
 *
 * <p>这些靶共享同一份 per-dex invoke 索引：第二个及之后的靶只做二分查找，不再重新扫 dex 字节码。
 * 用例要保证"索引复用"没有把后面的靶漏掉 —— 每个靶的调用方都必须被发现并 decompile。
 *
 * <p>需要 JIT（只有 java lane {@code --jit} 有区分力），见 {@link InlineTestSupport}。
 */
public class InlineMultiTargetTest {

  static final AtomicInteger hits = new AtomicInteger();

  static class Callee {
    static int f(int x) {
      return x + 1;
    }

    static int g(int x) {
      return x + 2;
    }
  }

  static class Caller {
    static int call(int x) {
      return Callee.f(x) * 7 + Callee.g(x);
    }
  }

  @TargetClass(Callee.class)
  static class CalleeHook {
    @MethodHook(isStatic = true)
    static int f(int x) {
      hits.incrementAndGet();
      return x + 100;
    }

    @MethodHook(isStatic = true)
    static int g(int x) {
      hits.incrementAndGet();
      return x + 200;
    }
  }

  public static void test() {
    if (!InlineTestSupport.jitAvailable()) {
      throw TestRunner.skip("JIT 未开启（-Xint 宿主）：用 JIT 宿主 跑本类");
    }
    TestRunner.run("multiTargetsShareIndex", () -> {
      Method caller = Caller.class.getDeclaredMethod("call", int.class);
      InlineTestSupport.check(
          InlineTestSupport.warmDecompileCompile(caller, () -> Caller.call(0), ExecutionOption.JIT_OPTIMIZED),
          "调用方编不上：" + InlineTestSupport.describe(caller));
      InlineTestSupport.check(Albatross.isCompiled(caller), "前置条件不成立：Caller.call 不是编译态");
      int r = Albatross.hookClass(CalleeHook.class);
      InlineTestSupport.check(r >= 2, "hookClass 装的靶数不对: " + r);
      try {
        // 两个靶各自触发一次发现；两个调用点都必须被 decompile，hook 才能都命中
        Albatross.flushInlinePrevent();
        InlineTestSupport.check(!Albatross.isCompiled(caller),
            "多靶装钩之后调用方仍是编译态（后面的靶没做发现/索引复用漏靶）："
                + InlineTestSupport.describe(caller));
        hits.set(0);
        int result = Caller.call(1);
        InlineTestSupport.check(hits.get() == 2,
            "两个靶的调用点没有全部命中：" + hits.get() + " 次（期望 2）");
        InlineTestSupport.check(result == 101 * 7 + 201, "hook 后的返回值不对: " + result);
        Albatross.log("InlineMultiTargetTest ok: result=" + result);
      } finally {
        Albatross.unhookClass(CalleeHook.class);
      }
    });
  }
}
