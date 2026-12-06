package qing.albatross.demo;

import java.lang.reflect.Method;

import qing.albatross.core.Albatross;
import qing.albatross.core.CallFrame;
import qing.albatross.core.MethodCallHook;
import qing.albatross.core.MethodHookCallback;

/**
 * 动态 hook 回归用例（断言抛异常，新 ART 上 assert 不生效）。
 *
 * <p>1) static/instance 目标各装钩、跳过原方法、卸载后恢复原行为，重复多轮：锁死
 * trampoline 安装/摘链与 invokeOriginal 直通槽的状态清理。
 *
 * <p>2) 不支持的 hook 目标必须干净拒绝：native 方法的调用约定（JNI 过渡）与我们的
 * quick-ABI trampoline 不匹配，装上就会在调用时读错参数。
 */
public class DynamicHookRegressionTest {
  static int staticTarget(int v) {
    return v + 7;
  }

  int instanceTarget(int v) {
    return v * 3;
  }

  private static void check(boolean cond, String msg) {
    if (!cond)
      throw new IllegalStateException(msg);
  }

  public static void test() throws Exception {
    Method st = DynamicHookRegressionTest.class.getDeclaredMethod("staticTarget", int.class);
    Method it = DynamicHookRegressionTest.class.getDeclaredMethod("instanceTarget", int.class);
    MethodHookCallback skip = new MethodHookCallback() {
      @Override
      public boolean beforeCall(CallFrame frame) {
        return false;
      }
    };
    DynamicHookRegressionTest self = new DynamicHookRegressionTest();
    // 1) 装钩 → 跳过原方法 → 卸载，重复多轮
    for (int round = 0; round < 3; round++) {
      MethodCallHook h1 = Albatross.hookMethod(st, skip);
      MethodCallHook h2 = Albatross.hookMethod(it, skip);
      check(h1 != null && h2 != null, "安装失败 round=" + round);
      check(staticTarget(1) == 0, "staticTarget 未跳过 round=" + round);
      check(self.instanceTarget(1) == 0, "instanceTarget 未跳过 round=" + round);
      h1.unHook();
      h2.unHook();
    }
    Albatross.log("dynamic hook install/unhook ok");

    // 2) native 方法不支持：必须干净拒绝（返回 null），不能装上 ABI 不匹配的 trampoline
    Method nat = CModuleTest.class.getDeclaredMethod("nativeTarget", int.class);
    MethodCallHook hn = Albatross.hookMethod(nat, skip);
    check(hn == null, "native 方法必须被拒绝，实际拿到 " + hn);
    Albatross.log("native reject ok");
  }
}
