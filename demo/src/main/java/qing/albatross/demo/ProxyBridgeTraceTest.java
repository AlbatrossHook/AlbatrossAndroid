package qing.albatross.demo;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.concurrent.atomic.AtomicInteger;

import qing.albatross.tracker.EventType;
import qing.albatross.tracker.MethodCallContext;
import qing.albatross.tracker.OceanSinker;
import qing.albatross.tracker.OceanTracker;

/**
 * 「trace 窗口里调用代理方法」的回归：代理方法绝不能被改写成解释器桥。
 *
 * <p>机理（ART 源码）：
 * 代理方法正常执行走 {@code art_quick_proxy_invoke_handler}，它的帧同样是
 * SaveRefsAndArgs 形态但帧底存的是**真实代理方法**（不是桥帧的 runtime 方法）。
 * ART 的 {@code ArtMethod::GetOatQuickMethodHeader} 正是靠
 * {@code entry == GetQuickProxyInvokeHandler()} 在函数开头提前返回 nullptr 来处理这种帧；
 * 一旦 entry 被改成 {@code art_quick_to_interpreter_bridge}，走栈就会落到
 * {@code FindOatMethodFor(代理方法)}：代理类的 dex cache 指向 java.lang.reflect.Proxy，
 * 拿代理方法的 method index 去解别人的 OatClass，在真机/模拟器上表现为
 * {@code FindOatMethodFor+150} SIGSEGV@0x10（方法级 trace 的 untrace 残余崩溃里出现过）。
 *
 * <p>本用例在 trace 窗口里反复调用代理方法，处理器内部构造 Throwable（fillInStackTrace
 * 会走 WalkStack，此时代理方法帧仍在栈上）——pre-fix 必崩/必错，修复后稳定通过。
 */
public class ProxyBridgeTraceTest {

  public interface Calc {
    int add(int a, int b);
  }

  /** 处理器里主动走栈：让 WalkStack 命中"代理方法的 quick 帧"这一形态 */
  static final class WalkingHandler implements InvocationHandler {
    @Override
    public Object invoke(Object proxy, Method method, Object[] args) {
      Throwable t = new Throwable("proxy-frame-walk");
      StackTraceElement[] trace = t.getStackTrace();
      int x = ((Integer) args[0]).intValue();
      int y = ((Integer) args[1]).intValue();
      // 只是为了让走栈结果不被优化掉
      return Integer.valueOf(x + y + (trace == null ? 1 : 0) - (trace == null ? 1 : 0));
    }
  }

  static final class CountingSinker extends OceanSinker {
    final AtomicInteger calls = new AtomicInteger();

    @Override
    public void call(MethodCallContext context, Member member) {
      calls.incrementAndGet();
    }
  }

  static void check(boolean cond, String message) {
    if (!cond)
      throw new AssertionError(message);
  }

  public static void test() throws Exception {
    if (!OceanTracker.init(0))
      throw new IllegalStateException("OceanTracker.init(0) failed");
    ClassLoader loader = ProxyBridgeTraceTest.class.getClassLoader();
    Calc calc = (Calc) Proxy.newProxyInstance(loader, new Class<?>[]{Calc.class}, new WalkingHandler());
    /* 预热：先跑一次让代理类/方法进入正常状态（类初始化与首个事件都发生在窗口外） */
    check(calc.add(1, 2) == 3, "proxy call (warmup) 结果不对");

    OceanTracker.setTraceScope(OceanTracker.kApplication);
    CountingSinker sinker = new CountingSinker();
    check(OceanTracker.traceMe(sinker, EventType.CALL), "traceMe 失败");
    int sum = 0;
    try {
      OceanTracker.syncTrace();
      for (int i = 0; i < 20000; i++)
        sum += calc.add(1, 2);
    } finally {
      if (OceanTracker.isCurrentThreadTraced())
        OceanTracker.stopTraceMe();
    }
    check(sum == 60000, "代理调用结果不对: " + sum);
    check(sinker.calls.get() > 0, "trace 窗口内没有收到任何 CALL 事件");
  }
}
