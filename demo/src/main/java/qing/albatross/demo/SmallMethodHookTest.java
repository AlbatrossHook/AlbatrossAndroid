package qing.albatross.demo;

import java.lang.reflect.Method;

import qing.albatross.annotation.ArgumentType;
import qing.albatross.annotation.ExecutionOption;
import qing.albatross.annotation.MethodHook;
import qing.albatross.core.Albatross;
import qing.albatross.exception.AlbatrossErr;
import qing.albatross.reflection.IntMethodDef;
import qing.albatross.reflection.StaticIntMethodDef;
import qing.albatross.reflection.StaticMethodDef;

/**
 * 小方法 hook：hook 一个 1 code unit 的私有方法，整条调用方链都必须被 decompile。
 *
 * <p>注意断言的前置条件：{@code !isCompiled(caller)} 只有在**调用方本来是编译态**时才有意义，
 * 否则"本来就没编译过"会让断言恒真（旧版本这里就是空转的，什么都没证明）。所以先把 c/d/e/f
 * 编上，编不上（-Xint 宿主）就 skip。
 */
public class SmallMethodHookTest {

  static class A {
    private int b() {
      return 1;
    }

    private int c() {
      return b();
    }

    private int d() {
      return c();
    }

    public static int e(A a) {
      return a.d();
    }

    public static int f(A a) {
      return e(a);
    }

  }

  static class AH {
    @MethodHook
    private int b() {
      return 2;
    }

    static IntMethodDef c;
    static IntMethodDef d;
    @ArgumentType(A.class)
    static StaticIntMethodDef e;
    @ArgumentType(A.class)
    static StaticIntMethodDef f;
  }

  private static Method caller(String name, Class<?>... params) throws NoSuchMethodException {
    Method m = A.class.getDeclaredMethod(name, params);
    m.setAccessible(true);
    return m;
  }

  static void test() throws AlbatrossErr {
    Method c;
    Method d;
    Method e;
    Method f;
    try {
      c = caller("c");
      d = caller("d");
      e = caller("e", A.class);
      f = caller("f", A.class);
      // 先把整条调用方链编上；否则下面的 !isCompiled 断言证明不了任何事情。
      // 每条都要先执行一次（刚链接的类里 entry 还是 resolution stub，编不了）。
      A instance = new A();
      boolean compiled = InlineTestSupport.warmDecompileCompile(c, () -> instance.c(), ExecutionOption.JIT_OPTIMIZED)
          & InlineTestSupport.warmDecompileCompile(d, () -> instance.d(), ExecutionOption.JIT_OPTIMIZED)
          & InlineTestSupport.warmDecompileCompile(e, () -> A.e(instance), ExecutionOption.JIT_OPTIMIZED)
          & InlineTestSupport.warmDecompileCompile(f, () -> A.f(instance), ExecutionOption.JIT_OPTIMIZED);
      if (!compiled) {
        throw TestRunner.skip("调用方链编不上（-Xint 宿主？）：c=" + Albatross.isCompiled(c)
            + " d=" + Albatross.isCompiled(d) + " e=" + Albatross.isCompiled(e)
            + " f=" + Albatross.isCompiled(f));
      }
    } catch (NoSuchMethodException | InterruptedException error) {
      throw TestRunner.skip("前置编译失败: " + error);
    }

    int r = Albatross.hookClass(AH.class, A.class);
    assert r > 0;
    assert !Albatross.isCompiled(AH.c.method);
    assert !Albatross.isCompiled(AH.d.method);
    assert !Albatross.isCompiled(AH.e.method);
    assert !Albatross.isCompiled(AH.f.method);

  }
}
