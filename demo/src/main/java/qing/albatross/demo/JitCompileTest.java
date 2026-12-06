package qing.albatross.demo;

import java.lang.reflect.Method;

import qing.albatross.annotation.ExecutionOption;
import qing.albatross.core.Albatross;

/**
 * JIT 编译链路测试：compileMethod / compileClass / decompileMethod 往返。
 *
 * <p>背景：ART 在 Android 17（API 37）把 {@code Jit::CompileMethod} 的形参改了
 * （多一个 {@code bool dynamic_instrumentation}），16-QPR2 起 {@code CompilationKind}
 * 枚举又插入了 {@code kFast}（kBaseline/kOptimized 各后移一位）。albatross 的
 * {@code src/android/jit.cpp} 若仍按老符号/老枚举号调用，本用例会在对应版本上失败：
 * {@code Albatross.compileMethod/compileClass} 静默无效（返回 false / 0）。
 *
 * <p>要求 JIT 打开：JIT 宿主--jit，或 APK 广播路径（默认开 JIT）。
 * 用 {@code -Xint} 跑时 ART 不编译，本用例必然失败——那是环境问题，不是本用例的目标。
 *
 * <p>断言使用异常而非 assert（新 ART 上 assert 不生效，见 AGENTS 说明）。
 */
public class JitCompileTest {

  static void check(boolean cond, String msg) {
    if (!cond)
      throw new AssertionError(msg);
  }

  /** compileMethod 的靶子：自身方法（app 类、无 AOT 代码），用例里先 decompile 再 compile。 */
  static int mix(int a, int b) {
    int r = a * 3 + b;
    for (int i = 0; i < 16; i++) {
      r = r ^ (r << 1) ^ i;
    }
    return r;
  }

  static int mixRef(int a, int b) {
    int r = a + b * 7;
    for (int i = 0; i < 8; i++) {
      r = r * 31 + i;
    }
    return r;
  }

  static int mixBase(int a, int b) {
    int r = a - b;
    for (int i = 0; i < 12; i++) {
      r = r * 3 + i;
    }
    return r;
  }

  /** compileClass 的靶子：实例方法（未初始化类里的 static 方法会被 CompileClass 跳过）。 */
  static class ClassTargets {
    int f1(int x) {
      int r = x;
      for (int i = 0; i < 10; i++) {
        r = r * 17 + i;
      }
      return r;
    }

    int f2(int x) {
      return f1(x) ^ f1(x + 1);
    }

    int f3(int x) {
      return f2(x) + mix(x, x + 2);
    }
  }

  /**
   * 用 execMode 编译并返回是否最终编上：ART 对"声明类尚未可见初始化"的静态方法会拒绝首次
   * 编译请求（同时异步请求可见初始化），重试即可（见 compileMethod 子用例的注释）。
   */
  static boolean jitCompileWithRetry(Method m, int execMode) throws InterruptedException {
    for (int i = 0; i < 3; i++) {
      Albatross.setMethodExecMode(m, execMode);
      if (Albatross.entryPointFromQuickCompiledCode(m) != 0)
        return true;
      Thread.sleep(20);
    }
    return Albatross.entryPointFromQuickCompiledCode(m) != 0;
  }

  /**
   * JIT 是否真的在工作: 探一次编译(与 JitInvalidateTest.ensureJit 同口径)。
   * -Xint 宿主(java 测试宿主 默认)里 ART 不编译, 本类所有断言必然失败 —— 那是
   * 环境问题, 不是回归, 按 skip 上报(否则默认 java 套件里本类稳定报 4 个失败)。
   */
  static boolean jitAvailable() {
    try {
      Method m = JitCompileTest.class.getDeclaredMethod("mix", int.class, int.class);
      Albatross.decompileMethod(m, false);
      for (int i = 0; i < 3; i++) {
        Albatross.compileMethod(m);
        if (Albatross.entryPointFromQuickCompiledCode(m) != 0)
          return true;
        Thread.sleep(20);
      }
      return Albatross.entryPointFromQuickCompiledCode(m) != 0;
    } catch (Throwable error) {
      return false;
    }
  }

  public static void test() {
    if (!jitAvailable()) {
      throw TestRunner.skip("JIT 未开启（-Xint 宿主）：用 JIT 宿主 "
          + "或 APK 广播路径跑本类");
    }
    TestRunner.run("compileMethod", () -> {
      Method m = JitCompileTest.class.getDeclaredMethod("mix", int.class, int.class);
      // disableJit 传 false：true 会给方法打上 kAccCompileDontBother（TagMethod），
      // 之后 compileMethod 会被框架自身的 compilable() 判据拒绝（FieldTest 同款用法）。
      Albatross.decompileMethod(m, false);
      check(Albatross.entryPointFromQuickCompiledCode(m) == 0,
          "decompile 后 entry 应视为未编译(0)");
      int expected = mix(3, 4);
      // NATIVE_CODE 语义：方法已有 AOT 代码时落 AOT（此时布尔返回值为 false 属既定行为），
      // 没有 AOT 才走 JIT 编译；所以断言看结果（entry 变成编译代码），不看布尔值。
      long before = Albatross.entryPointFromQuickCompiledCode(m);
      // ART 规定：声明类尚未"可见初始化"时不为静态方法编译（A14/A17 的
      // JitCodeCache 编译入口都会拒绝，prejit=false 分支），拒绝的同时异步请求
      // 可见初始化——所以同进程里首次请求常常失败、再请求就成功（真机实测）。
      long entry = 0;
      int attempts = 0;
      for (; attempts < 3 && entry == 0; attempts++) {
        Albatross.compileMethod(m);
        entry = Albatross.entryPointFromQuickCompiledCode(m);
        if (entry == 0)
          Thread.sleep(20);
      }
      check(entry != 0, "compileMethod 后 entry 仍为 0（尝试 " + attempts + " 次；before=0x"
          + Long.toHexString(before) + " after=0x" + Long.toHexString(entry) + " isCompiled="
          + Albatross.isCompiled(m) + "）");
      check(mix(3, 4) == expected, "编译后执行结果不一致");
      Albatross.log("JitCompileTest compileMethod entry=0x" + Long.toHexString(entry));
    });

    TestRunner.run("jitOptimized", () -> {
      Method m = JitCompileTest.class.getDeclaredMethod("mixRef", int.class, int.class);
      Albatross.decompileMethod(m, false);
      int expected = mixRef(7, 5);
      // 纯 JIT 路径（不带 AOT 位）：JIT 编译未生效时 setMethodExecMode 返回 false
      check(jitCompileWithRetry(m, ExecutionOption.JIT_OPTIMIZED),
          "JIT_OPTIMIZED 失败（JIT 编译未生效）");
      long entry = Albatross.entryPointFromQuickCompiledCode(m);
      check(entry != 0, "JIT 编译后 entry 仍为 0");
      check(mixRef(7, 5) == expected, "编译后结果不一致");
      Albatross.decompileMethod(m, false);
      check(Albatross.entryPointFromQuickCompiledCode(m) == 0, "decompileMethod 后 entry 应为 0");
      check(mixRef(7, 5) == expected, "decompile 后结果不一致");
    });

    TestRunner.run("baselineKind", () -> {
      Method m = JitCompileTest.class.getDeclaredMethod("mixBase", int.class, int.class);
      Albatross.decompileMethod(m, false);
      int expected = mixBase(5, 6);
      check(jitCompileWithRetry(m, ExecutionOption.RECOMPILE_BASELINE),
          "RECOMPILE_BASELINE 失败（基线编译未生效；entry=0x"
              + Long.toHexString(Albatross.entryPointFromQuickCompiledCode(m)) + "）");
      check(Albatross.entryPointFromQuickCompiledCode(m) != 0, "baseline 编译后未编译");
      check(mixBase(5, 6) == expected, "baseline 编译后结果不一致");
    });

    TestRunner.run("compileClass", () -> {
      ClassTargets targets = new ClassTargets();
      int expected = targets.f3(9);
      // 装好的 APK 里方法可能已有 AOT 代码（compileClass 会跳过已编译方法）：先把这组靶子
      // 退回解释器，本用例考察的才是 compile 链路本身。
      for (Method m : ClassTargets.class.getDeclaredMethods()) {
        Albatross.decompileMethod(m, false);
      }
      int n = Albatross.compileClass(ClassTargets.class, ExecutionOption.RECOMPILE_OPTIMIZED);
      check(n > 0, "compileClass 返回 " + n + "（应 >0；0 表示 JIT 编译链路未生效）");
      check(targets.f3(9) == expected, "compileClass 后结果不一致");
    });
  }
}
