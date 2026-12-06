package qing.albatross.demo;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

import qing.albatross.core.Albatross;
import qing.albatross.core.CallFrame;
import qing.albatross.core.MethodCallHook;
import qing.albatross.core.MethodHookCallback;

/**
 * 「动态 hook 不能覆盖代理方法」的回归：{@code Albatross.hookMethod(代理方法)} 必须被拒绝。
 *
 * <p>机理：代理类生成的方法 entry 原本是 {@code art_quick_proxy_invoke_handler}，ART 的
 * {@code ArtMethod::GetOatQuickMethodHeader} 在开头就按 entry 等于它返回 nullptr——代理类的
 * dex class def 索引是合成的，正常路径根本不会去解 OatClass。动态 hook 把 entry 换成
 * trampoline 后，这个提前返回的保险没了，栈遍历会落到 {@code FindOatMethodFor(代理方法)}
 * 拿到别人的 OatClass（CHECK / SIGSEGV@0x10 的崩溃形态）。代理方法也无法通过 {@code Instrumentation::Deoptimize}
 * 之外的手段安全卸载，因此与 native 方法同策略：明确拒绝（hookMethod 返回 null）。
 *
 * <p>pre-fix：hookMethod 返回非 null（或安装期直接崩）；post-fix：返回 null 且代理调用照常。
 * 处理器内部构造 Throwable 主动走栈，保证"若装上了"必然触发代理帧的取头路径。
 */
public class DynamicHookProxyTest {

  public interface Greeter {
    int greet(int v);
  }

  /** 调一次就构造 Throwable：fillInStackTrace 会走 WalkStack，代理方法的 quick 帧在栈上 */
  static final class WalkingHandler implements InvocationHandler {
    @Override
    public Object invoke(Object proxy, Method method, Object[] args) {
      Throwable t = new Throwable("proxy-frame-walk");
      int n = t.getStackTrace().length;
      return Integer.valueOf(((Integer) args[0]).intValue() * 2 + (n < 0 ? 1 : 0));
    }
  }

  static void check(boolean cond, String message) {
    if (!cond)
      throw new AssertionError(message);
  }

  public static void test() throws Exception {
    ClassLoader loader = DynamicHookProxyTest.class.getClassLoader();
    Greeter greeter = (Greeter) Proxy.newProxyInstance(loader, new Class<?>[]{Greeter.class},
        new WalkingHandler());
    check(greeter.greet(3) == 6, "proxy before hook: " + greeter.greet(3));
    Method target = greeter.getClass().getMethod("greet", int.class);
    check(Proxy.isProxyClass(target.getDeclaringClass()), "target must be declared by proxy class");

    MethodCallHook hook = null;
    try {
      hook = Albatross.hookMethod(target, new MethodHookCallback() {
        @Override
        public boolean beforeCall(CallFrame frame) {
          return true;
        }
      });
      check(hook == null, "proxy method must be rejected by hookMethod, got " + hook);
    } finally {
      if (hook != null)
        hook.unHook();
    }
    check(greeter.greet(4) == 8, "proxy after rejected hook: " + greeter.greet(4));
  }
}
