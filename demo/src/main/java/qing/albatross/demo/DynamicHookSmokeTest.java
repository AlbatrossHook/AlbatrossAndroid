package qing.albatross.demo;

import java.lang.reflect.Method;
import java.util.Arrays;

import qing.albatross.core.Albatross;
import qing.albatross.core.CallFrame;
import qing.albatross.core.MethodCallHook;
import qing.albatross.core.MethodHookCallback;

/**
 * 动态 hook 最小接线用例（每平台先跑它，再跑 DynamicHookTest/StressTest）：只关心"trampoline 到底有没有被执行"。
 * probeA 的 beforeCall 跳过原方法并写死结果，结果值本身就是 trampoline 的命中证据
 * （被解释器快速路径绕过时 probeA 返回 42）；probeB 继续执行原方法，验证参数/返回值链路。
 * P.add 验证实例方法的 this/参数读写与 afterCall 结果视图。
 */
public class DynamicHookSmokeTest {
  static int probeA(int a) { return a * 2; }

  static int probeB(int a) { return a * 3; }

  static class P {
    int add(int a, int b) {
      return a + b;
    }

    double mixedFp(double d0, float f1, double d2, float f3) {
      return d0 + f1 + d2 + f3;
    }

    double manyFp(double d0, float f1, double d2, float f3, double d4, float f5) {
      return d0 + f1 + d2 + f3 + d4 + f5;
    }
  }

  static int calledA = 0;
  static int calledB = 0;
  static int calledThrower = 0;
  static void thrower() {
    throw new IllegalStateException("boom");
  }

  public static void test() throws Exception {
    Method ma = DynamicHookSmokeTest.class.getDeclaredMethod("probeA", int.class);
    MethodCallHook h1 = Albatross.hookMethod(ma, new MethodHookCallback() {
      @Override
      public boolean beforeCall(CallFrame frame) {
        calledA++;
        frame.setResult(100);
        return false; // 跳过原方法
      }
    });
    int r1 = probeA(21);
    Albatross.log("probeA r=" + r1 + " called=" + calledA + " hook=" + (h1 != null));
    if (h1 == null || calledA != 1 || r1 != 100)
      throw new IllegalStateException("probeA bypassed: hook=" + (h1 != null) + " called=" + calledA + " r=" + r1);

    Method mb = DynamicHookSmokeTest.class.getDeclaredMethod("probeB", int.class);
    MethodCallHook h2 = Albatross.hookMethod(mb, new MethodHookCallback() {
      @Override
      public boolean beforeCall(CallFrame frame) {
        calledB++;
        return true; // 继续执行原方法
      }
    });
    int r2 = probeB(7);
    Albatross.log("probeB r=" + r2 + " called=" + calledB + " hook=" + (h2 != null));
    if (h2 == null || calledB != 1 || r2 != 21)
      throw new IllegalStateException("probeB bypassed: hook=" + (h2 != null) + " called=" + calledB + " r=" + r2);

    // 实例方法：this/参数读写 + afterCall 结果视图
    Method add = P.class.getDeclaredMethod("add", int.class, int.class);
    final int[] seen = new int[4];
    final Object[] res = new Object[1];
    final Object[] thisSeen = new Object[1];
    MethodCallHook h3 = Albatross.hookMethod(add, new MethodHookCallback() {
      @Override
      public boolean beforeCall(CallFrame frame) {
        seen[0] = frame.getParamInt(0);
        seen[1] = frame.getParamInt(1);
        thisSeen[0] = frame.getThis();
        frame.setParamInt(1, 30);
        seen[2] = frame.getParamInt(1);
        seen[3] = Arrays.deepToString(frame.getArguments()).length();
        return true;
      }

      @Override
      public void afterCall(CallFrame frame) {
        res[0] = frame.getResult();
        Albatross.log("afterCall result=" + res[0] + " class="
            + (res[0] == null ? "null" : res[0].getClass().getName()));
      }
    });
    P p = new P();
    int r3 = p.add(10, 20);
    Albatross.log("add r=" + r3 + " seen=" + seen[0] + "," + seen[1] + "," + seen[2] + ",argsLen=" + seen[3]
        + " this=" + (thisSeen[0] instanceof P) + " after=" + res[0]);
    if (h3 == null || r3 != 40 || seen[0] != 10 || seen[1] != 20 || seen[2] != 30 || !(thisSeen[0] instanceof P)
        || !Integer.valueOf(40).equals(res[0]))
      throw new IllegalStateException("add failed: r=" + r3 + " seen=" + seen[0] + "," + seen[1] + "," + seen[2]
          + " this=" + (thisSeen[0] instanceof P) + " after=" + res[0]);
    h3.unHook();

    // FP 参数：4 个（全在 xmm）+ 6 个（后两个落栈）
    Method mf = P.class.getDeclaredMethod("mixedFp", double.class, float.class, double.class, float.class);
    final double[] fpSeen = new double[4];
    MethodCallHook h4 = Albatross.hookMethod(mf, new MethodHookCallback() {
      @Override
      public boolean beforeCall(CallFrame frame) {
        fpSeen[0] = frame.getParamDouble(0);
        fpSeen[1] = frame.getParamFloat(1);
        fpSeen[2] = frame.getParamDouble(2);
        fpSeen[3] = frame.getParamFloat(3);
        return true;
      }
    });
    double rf = p.mixedFp(1.5, 2.5f, 3.5, 4.5f);
    Albatross.log("mixedFp r=" + rf + " seen=" + fpSeen[0] + "," + fpSeen[1] + "," + fpSeen[2] + "," + fpSeen[3]);
    if (h4 == null || fpSeen[0] != 1.5 || fpSeen[1] != 2.5 || fpSeen[2] != 3.5 || fpSeen[3] != 4.5)
      throw new IllegalStateException("mixedFp seen=" + fpSeen[0] + "," + fpSeen[1] + "," + fpSeen[2] + "," + fpSeen[3]);
    h4.unHook();

    Method mf2 = P.class.getDeclaredMethod("manyFp", double.class, float.class, double.class, float.class,
        double.class, float.class);
    final double[] fp2 = new double[6];
    MethodCallHook h5 = Albatross.hookMethod(mf2, new MethodHookCallback() {
      @Override
      public boolean beforeCall(CallFrame frame) {
        fp2[0] = frame.getParamDouble(0);
        fp2[1] = frame.getParamFloat(1);
        fp2[2] = frame.getParamDouble(2);
        fp2[3] = frame.getParamFloat(3);
        fp2[4] = frame.getParamDouble(4);
        fp2[5] = frame.getParamFloat(5);
        return true;
      }
    });
    double rf2 = p.manyFp(1.5, 2.5f, 3.5, 4.5f, 5.5, 6.5f);
    Albatross.log("manyFp r=" + rf2 + " seen=" + fp2[0] + "," + fp2[1] + "," + fp2[2] + "," + fp2[3] + "," + fp2[4] + "," + fp2[5]);
    if (h5 == null || fp2[0] != 1.5 || fp2[1] != 2.5 || fp2[2] != 3.5 || fp2[3] != 4.5 || fp2[4] != 5.5
        || fp2[5] != 6.5)
      throw new IllegalStateException("manyFp seen=" + fp2[0] + "," + fp2[1] + "," + fp2[2] + "," + fp2[3] + "," + fp2[4]
          + "," + fp2[5]);
    h5.unHook();

    // void 返回 + 原方法抛异常：beforeCall 放行、afterCall 必须执行并看到 throwable
    Method th = DynamicHookSmokeTest.class.getDeclaredMethod("thrower");
    final boolean[] after = {false};
    final Object[] thrown = new Object[1];
    MethodCallHook h6 = Albatross.hookMethod(th, new MethodHookCallback() {
      @Override
      public boolean beforeCall(CallFrame frame) {
        calledThrower++;
        return true;
      }

      @Override
      public void afterCall(CallFrame frame) {
        after[0] = true;
        thrown[0] = frame.getThrowable();
      }
    });
    String msg = null;
    try {
      thrower();
    } catch (IllegalStateException e) {
      msg = e.getMessage();
    }
    Albatross.log("thrower hook=" + (h6 != null) + " called=" + calledThrower + " after=" + after[0] + " msg=" + msg
        + " thrown=" + thrown[0]);
    if (h6 == null || calledThrower != 1 || !after[0] || !"boom".equals(msg) || !(thrown[0] instanceof IllegalStateException))
      throw new IllegalStateException("thrower: hook=" + (h6 != null) + " called=" + calledThrower + " after=" + after[0]
          + " msg=" + msg + " thrown=" + thrown[0]);
    h6.unHook();

    if (h1 != null) h1.unHook();
    if (h2 != null) h2.unHook();
    if (probeA(21) != 42 || probeB(7) != 21)
      throw new IllegalStateException("unhook failed");
    Albatross.log("probe unhook ok");
  }
}
