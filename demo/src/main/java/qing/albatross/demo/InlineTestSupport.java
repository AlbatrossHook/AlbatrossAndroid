package qing.albatross.demo;

import java.lang.reflect.Method;

import qing.albatross.annotation.ExecutionOption;
import qing.albatross.core.Albatross;

/**
 * 内联防护用例的公共工具。不叫 *Test，不会被运行器的测试类扫描选中。
 *
 * <p>背景见 {@link InlineHookTest}。
 *
 * <p><b>跑哪条链路才有意义</b>：ART 对 java-debuggable 进程**整体关闭内联** ——
 * {@code HInliner::Run()} 在 {@code graph_->IsDebuggable()} 时直接返回，而 JIT 的
 * debuggable 来自 {@code Runtime::IsJavaDebuggable()}（A34 art/compiler/jit/jit_compiler.cc:72），
 * dex2oat 侧同理（{@code --debuggable} → graph debuggable）。demo 的 debug APK 是 debuggable，
 * 所以在 APK 广播链路里根本形不成内联副本，只有"阴性对照"会走 skip 分支；
 * 真正有区分力的链路是 JIT 开启、非 -Xint 的宿主（进程内 JVM 不是
 * debuggable）。另外 debuggable 进程也不用 app 的 AOT 代码（{@code CanUseAotCode}），
 * 所以 {@link AotInlineHookTest} 在 debug APK 上一律 skip。
 */
final class InlineTestSupport {

  private InlineTestSupport() {
  }

  static final String DEBUGGABLE_HINT =
      "（debug APK 是 java-debuggable，ART 在这种进程里整体关闭内联 jit_compiler.cc:72 / "
          + "inliner.cc 的 graph->IsDebuggable；在 JIT 开启的宿主里跑才有真实内联）";

  static void check(boolean cond, String msg) {
    if (!cond)
      throw new AssertionError(msg);
  }

  /**
   * 编译并重试（ART 对"声明类尚未可见初始化"的静态方法会拒绝首次编译请求，同 JitCompileTest）。
   *
   * <p>调用方必须**先被真正执行过一次**：刚链接的类里静态/直接方法的 entry 还是 per-method
   * resolution trampoline（{@code ENTRY_RESOLUTION}），框架的 {@code MethodRecord::compilable()}
   * 只接受解释器入口，编译请求会被直接拒掉（返回 4）。调用一次即完成解析。
   */
  static boolean compileWithRetry(Method m, int execMode) throws InterruptedException {
    for (int i = 0; i < 3; i++) {
      Albatross.setMethodExecMode(m, execMode);
      if (Albatross.isCompiled(m))
        return true;
      Thread.sleep(20);
    }
    return Albatross.isCompiled(m);
  }

  /** 先执行一次（完成方法解析，让 entry 从 resolution stub 变成解释器入口），再 decompile + 编译。 */
  static boolean warmDecompileCompile(Method m, Runnable warm, int execMode) throws InterruptedException {
    if (warm != null)
      warm.run();
    Albatross.decompileMethod(m, false);
    return compileWithRetry(m, execMode);
  }

  static int jitProbe(int x) {
    return x * 3 + 1;
  }

  /** JIT 是否真的在工作（-Xint 宿主里 ART 不编译，所有内联相关断言都会失真）。 */
  static boolean jitAvailable() {
    try {
      Method m = InlineTestSupport.class.getDeclaredMethod("jitProbe", int.class);
      /* 先真正执行一次：A15+ 未解析过的静态方法 entry 是 per-method resolution trampoline，
       * 解释执行也不会回写 entry；ART 的 JIT 在 declaring class 还不是 visibly initialized
       * 时会拒绝编译请求并异步请求 visible-init（A15 jit_code_cache.cc:1655），所以首次
       * 请求经常失败、重试才成功。这里先 warm 一次把"没解析过"这个变量排掉，剩下的
       * visible-init 延迟交给 compileWithRetry 的 3 次重试。 */
      jitProbe(0);
      Albatross.decompileMethod(m, false);
      return compileWithRetry(m, ExecutionOption.JIT_OPTIMIZED);
    } catch (Throwable error) {
      return false;
    }
  }

  static String kindName(int kind) {
    switch (kind) {
      case Albatross.ENTRY_INTERPRETER:
        return "interpreter";
      case Albatross.ENTRY_INTERPRETER_NTERP:
        return "nterp";
      case Albatross.ENTRY_JNI:
        return "jni";
      case Albatross.ENTRY_RESOLUTION:
        return "resolution";
      case Albatross.ENTRY_TRAMPOLINE:
        return "trampoline";
      case Albatross.ENTRY_JNI_TRAMPOLINE:
        return "jni-trampoline";
      case Albatross.ENTRY_JIT:
        return "jit";
      case Albatross.ENTRY_AOT:
        return "aot";
      default:
        return "unknown(" + kind + ")";
    }
  }

  static String describe(Method m) {
    return m.getDeclaringClass().getSimpleName() + "." + m.getName()
        + " size=" + Albatross.getMethodCodeSize(m)
        + " entry=" + kindName(Albatross.getMethodEntryKind(m));
  }

  /**
   * 装钩但先关掉内联防护，用来构造"hook 之前内联副本已经存在"的现场（AOT / 已编译 JIT 调用方）。
   * 防护开关是全局的，必须成对使用。
   */
  static int hookWithoutInlinePrevent(Class<?> hooker) throws Exception {
    int old = Albatross.getInlineMaxCodeUnits();
    Albatross.setInlineMaxCodeUnits(0);
    try {
      return Albatross.hookClass(hooker);
    } finally {
      Albatross.setInlineMaxCodeUnits(old);
    }
  }

  /** preventMethodInlining 只是入队，真正的 decompile 在 transactionEnd 里做。 */
  static int[] runInlinePrevent(Method target) {
    Albatross.transactionBegin();
    try {
      return Albatross.preventMethodInlining(target);
    } finally {
      Albatross.transactionEnd(true);
    }
  }
}
