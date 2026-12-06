package qing.albatross.demo;

import java.lang.reflect.Field;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import qing.albatross.core.Albatross;
import qing.albatross.core.CallFrame;
import qing.albatross.core.MethodCallHook;
import qing.albatross.core.MethodHookCallback;

/**
 * invokeOriginal「直通槽」回归 —— 覆盖 pitfall-dynhook-clone-method-id-20261007 里那条
 * 「武装按链头 record 算键、解除按被 invoke 的 record 算键」的缺陷（键公式不一致 → 残留键
 * 让本线程下一次调用静默跳过一次 hook）。
 *
 * 机制：invokeOriginal 反射真实方法，反射会再次进入被 hook 方法的 trampoline，靠入口直通槽放行
 * （键 = 链头 record ^ 本线程线程指针，目标 = 被 invoke 的 record 的原 entry）。解除必须清掉
 * **当场实际写的那个键**；按被 invoke 的 record 另算一个键就会漏清，残留键留在链头上，之后本线程
 * 的一次调用命中它 → 静默跳过链头那一层的 hook。
 *
 * 可达性（决定用例怎么写）：Java 层 `Albatross.hookMethod` 以 Member（`Method.equals` 按
 * 声明类+名字+参数）为键缓存句柄 —— 同一方法在普通用法下只有**一个** dyn record，链头恒等于
 * 被 invoke 的 record，两个键公式重合，缺陷是**潜伏**的；只有并发抢装（`putIfAbsent` 竞态）或
 * 在途 dispatch 期间换主这类微秒级瞬态里才会出现「链头 ≠ record」。因此这里不追求确定性复现，
 * 而是钉住它一旦可达就会破坏的两件事：
 *   用例 1（确定性）：反射按接收方分发（invokeOriginal 语义）+ 「invokeOriginal 之后，本线程
 *     后续调用不得被直通键吞掉」——把解除整个去掉，本用例就会红（可用它验证用例确实敏感）；
 *   用例 2（抖动护栏）：另一方法上并发装/卸（打 native install/uninstall 与状态锁），本方法持续
 *     调用 + 偶发漂移；收尾后一次干净调用必须恰好进一次 hook（吞掉这次 = 残留键/竞态）。
 */
public class DynamicHookPassthroughTest {

  static void check(boolean cond, String msg) {
    if (!cond)
      throw new AssertionError(msg);
  }

  public static class Base {
    public int virt(int x) {
      return x + 1;
    }

    /** 抖动专用方法：反复 hook/unHook 它，给动态 hook 的安装/卸载与状态锁上压力。 */
    public int churnTarget(int x) {
      return x + 2;
    }
  }

  /**
   * 覆盖 virt **并调 super**：以 Drifted 实例调用时，覆盖版会先进 Base.virt（被 hook），
   * 而 hook 里 invokeOriginal 的反射分发按接收方又落回这个覆盖版 —— 这就是"漂移"(drift)。
   * 不用 frame.setThis()：它在"捕获点根基化"路径（x86-32 无 refBridge）把新引用建在自己的
   * JNI 过渡帧里、返回即失效。
   */
  public static class Drifted extends Base {
    static AtomicInteger runs = new AtomicInteger();

    @Override
    public int virt(int x) {
      runs.incrementAndGet();
      return super.virt(x);
    }
  }

  static final MethodHookCallback NOOP = new MethodHookCallback() {
    @Override
    public boolean beforeCall(CallFrame frame) {
      return true;
    }
  };

  static final List<MethodCallHook> handles = new ArrayList<>();

  static MethodCallHook track(MethodCallHook h) {
    handles.add(h);
    return h;
  }

  static void unhookAll() {
    for (MethodCallHook h : handles)
      h.unHook();
    handles.clear();
  }

  // ------------------------------------------------------------------
  // 用例 1（确定性）：反射分发语义 + 「invokeOriginal 之后后续调用不得被直通键吞掉」
  // ------------------------------------------------------------------
  static void testInvokeOriginalDispatchAndResidualKey() throws Exception {
    Method m = Base.class.getDeclaredMethod("virt", int.class);
    final AtomicInteger c1 = new AtomicInteger();
    final AtomicInteger c2 = new AtomicInteger();
    final Drifted drifted = new Drifted();
    final Base base = new Base();
    Drifted.runs.set(0);
    try {
      MethodCallHook h = track(Albatross.hookMethod(m, new MethodHookCallback() {
        @Override
        public boolean beforeCall(CallFrame frame) {
          c1.incrementAndGet();
          return true;
        }
      }));
      MethodCallHook h2 = track(Albatross.hookMethod(m, new MethodHookCallback() {
        @Override
        public boolean beforeCall(CallFrame frame) {
          c2.incrementAndGet();
          return true;
        }
      }));
      check(h != null && h2 != null, "hook 安装失败");
      check(h == h2, "同一 Member 应复用同一句柄（回调聚合）");

      // 以 Drifted 实例调用：覆盖版 → super.virt（进 trampoline，回调各 1 次）→ hook 的
      // invokeOriginal 按接收方分发回覆盖版（runs 第 2 次）→ 再 super.virt 进 trampoline，
      // 这次命中直通键、直接放行到原实现（不再触发回调）
      int v = drifted.virt(1);
      check(Drifted.runs.get() == 2 && v == 2,
          "用例前提不成立：invokeOriginal 未按接收方分发到覆盖版（runs=" + Drifted.runs.get() + " v=" + v + "）");
      check(c1.get() == 1 && c2.get() == 1,
          "直通键应在第二次进 trampoline 时被命中消费（回调各 1 次）：c1=" + c1.get() + " c2=" + c2.get());

      // 关键不变量：一次"直通未命中"之后，本线程后续调用不能被残留键吞掉
      for (int i = 2; i <= 4; i++) {
        int before1 = c1.get();
        int before2 = c2.get();
        int r = base.virt(i);
        check(r == i + 1, "第 " + i + " 次调用结果=" + r + "（应为原实现 i+1）");
        check(c1.get() == before1 + 1 && c2.get() == before2 + 1,
            "第 " + i + " 次调用疑似被直通键吞掉：c1 " + before1 + "->" + c1.get()
                + " c2 " + before2 + "->" + c2.get());
      }
      check(Drifted.runs.get() == 2, "后续调用不应再分发到覆盖版：runs=" + Drifted.runs.get());
    } finally {
      unhookAll();
    }
  }

  // ------------------------------------------------------------------
  // 用例 2（抖动护栏）：并发装/卸 + 在途 invokeOriginal + 偶发漂移；
  // 收尾后一次干净调用必须恰好进一次 hook。
  // ------------------------------------------------------------------
  static void testChurnDuringInvokeOriginal() throws Exception {
    Method m = Base.class.getDeclaredMethod("virt", int.class);
    Method churnM = Base.class.getDeclaredMethod("churnTarget", int.class);
    final AtomicInteger calls = new AtomicInteger();
    final AtomicBoolean stop = new AtomicBoolean(false);
    final Base base = new Base();
    Thread[] churners = null;
    try {
      // 主体 hook：只计数（return true → 每次调用都走一遍 invokeOriginal 直通）
      MethodCallHook main = track(Albatross.hookMethod(m, new MethodHookCallback() {
        @Override
        public boolean beforeCall(CallFrame frame) {
          calls.incrementAndGet();
          return true;
        }
      }));
      check(main != null, "hook 安装失败");

      // 抖动线程：另一方法上反复装/卸（走 native install/uninstall + dyn_state_lock，
      // 与主方法的武装/解除并发，压锁与卸载路径）。
      // 并发 hookMethod/unHook 撞上"句柄刚失效、还没从缓存表摘掉"的窗口时，旧实现会让
      // IllegalStateException("hook handle is dead") 从 putIfAbsent 分支的 prev.addHook
      // 直接逃到调用方（线程未捕获异常打死进程，见
      // 现在 hookMethod 承诺并发安全：逃逸的异常一条都不允许有（计数断言见下）。
      churners = new Thread[2];
      final AtomicInteger churnRace = new AtomicInteger();
      final AtomicReference<Throwable> churnEscaped = new AtomicReference<>();
      for (int i = 0; i < churners.length; i++) {
        churners[i] = new Thread(() -> {
          while (!stop.get()) {
            try {
              MethodCallHook h = Albatross.hookMethod(churnM, NOOP);
              if (h != null)
                h.unHook();
            } catch (Throwable t) {
              churnEscaped.compareAndSet(null, t);
              churnRace.incrementAndGet();
            }
          }
        }, "PassthroughChurn" + i);
        churners[i].start();
      }

      long deadline = System.currentTimeMillis() + 2500;
      long iters = 0;
      while (System.currentTimeMillis() < deadline) {
        base.virt(1);
        iters++;
      }
      stop.set(true);
      for (Thread t : churners)
        t.join(3000);
      churners = null;

      Albatross.log("passthrough churn: iters=" + iters + " calls=" + calls.get()
          + " apiRace=" + churnRace.get());
      check(churnRace.get() == 0, "并发 hook/unHook 时 hookMethod 抛异常逃逸 "
          + churnRace.get() + " 次，首个: " + churnEscaped.get());
      // 单线程、同一条稳定的链：每次调用恰好进一次回调（多了=直通失败自愈、少了=被键吞掉）
      check(calls.get() == iters,
          "主 hook 次数应恰好等于调用次数：calls=" + calls.get() + " iters=" + iters);

      // 收尾（单线程、无并发装卸）：此刻本线程若还握着直通键，只可能是残留键 —— 它会吞掉这次
      Thread.sleep(50);
      int before = calls.get();
      int r = base.virt(2);
      check(r == 3, "收尾调用结果=" + r + "（应为 2+1）");
      check(calls.get() == before + 1,
          "收尾后一次干净调用未恰好进一次 hook：delta=" + (calls.get() - before) + "（残留直通键会吞掉这次）");
    } finally {
      stop.set(true);
      if (churners != null) {
        for (Thread t : churners) {
          try {
            t.join(1000);
          } catch (InterruptedException ignore) {
          }
        }
      }
      unhookAll();
    }
  }

  // ------------------------------------------------------------------
  // 用例 3（直接回归）：只做并发 hook/unHook，零容忍异常逃逸。
  // 旧实现在 putIfAbsent 拿到"已被并发 unHook、但还没从缓存表摘掉"的句柄时，
  // prev.addHook 抛 IllegalStateException("hook handle is dead") 逃到调用方；
  // 多线程插件 / 装-卸-重装并行的自动化里，这就是一条未捕获异常打死进程。
  // ------------------------------------------------------------------
  static void testHookUnhookChurnNoDeadHandle() throws Exception {
    final Method churnM = Base.class.getDeclaredMethod("churnTarget", int.class);
    final AtomicBoolean stop = new AtomicBoolean(false);
    final AtomicReference<Throwable> escaped = new AtomicReference<>();
    final AtomicInteger installs = new AtomicInteger();
    final int threadCount = 4;
    Thread[] workers = new Thread[threadCount];
    for (int i = 0; i < threadCount; i++) {
      workers[i] = new Thread(() -> {
        while (!stop.get()) {
          try {
            MethodCallHook h = Albatross.hookMethod(churnM, NOOP);
            if (h != null) {
              installs.incrementAndGet();
              h.unHook();
            }
          } catch (Throwable t) {
            // 只记第一个并退出：钩子 API 承诺并发安全，任何逃逸都是回归
            escaped.compareAndSet(null, t);
            return;
          }
        }
      }, "DynHookHandleChurn" + i);
      workers[i].start();
    }
    long deadline = System.currentTimeMillis() + 1200;
    while (System.currentTimeMillis() < deadline)
      Thread.sleep(20);
    stop.set(true);
    for (Thread t : workers)
      t.join(3000);

    Albatross.log("dynhook handle churn: installs=" + installs.get() + " threads=" + threadCount);
    Throwable t = escaped.get();
    check(t == null, "并发 hook/unHook 时 hookMethod 抛出异常逃逸: " + t);
    check(installs.get() > 0, "抖动期间一次 hook 都没装上（用例前提不成立）");

    // 竞态收尾后（单线程）句柄缓存必须仍可用：新装的回调要真的被分发。
    final AtomicInteger calls = new AtomicInteger();
    MethodCallHook h = Albatross.hookMethod(churnM, new MethodHookCallback() {
      @Override
      public boolean beforeCall(CallFrame frame) {
        calls.incrementAndGet();
        return true;
      }
    });
    check(h != null, "抖动后重新 hook 返回 null");
    try {
      int r = new Base().churnTarget(1);
      check(r == 3, "churnTarget(1) 结果=" + r + "（应为 1+2）");
      check(calls.get() == 1, "抖动后新装的回调未被分发：calls=" + calls.get());
    } finally {
      h.unHook();
    }
  }

  // ------------------------------------------------------------------
  // 用例 4（确定性回归）：句柄"已失效但还留在缓存表"时，hookMethod 不得抛异常、
  // 也不得把死句柄返回给调用方。
  // 真实竞态里这个状态存在一个窗口：unHook 先置 listenerId=0（句柄失效），最后才
  // onDynHookRemoved 摘表；putIfAbsent 恰好落在这个窗口里就会拿到死句柄。这里用
  // "正常卸载（native 记录已摘）后把死句柄放回缓存"把这个窗口静止化：旧实现会先在
  // get 分支 addHook 抛 ISE（有兜），随后自己的 putIfAbsent 又拿到它，prev.addHook
  // 的 ISE 直接逃到调用方 —— 本用例 100% 复现；新实现条件摘除死条目后重新安装。
  // ------------------------------------------------------------------
  @SuppressWarnings("unchecked")
  static void testDeadHandleLeftInCache() throws Exception {
    Method m = Base.class.getDeclaredMethod("churnTarget", int.class);
    MethodCallHook dead = Albatross.hookMethod(m, NOOP);
    check(dead != null, "预置 hook 安装失败");
    dead.unHook(); // 完整卸载：native 记录已摘、listenerId=0、已从缓存摘除
    Field field = Albatross.class.getDeclaredField("dynHookHandles");
    field.setAccessible(true);
    Map<Member, MethodCallHook> handles = (Map<Member, MethodCallHook>) field.get(null);
    handles.putIfAbsent(m, dead); // 复刻竞态窗口里的状态：死句柄仍在缓存里
    final AtomicInteger calls = new AtomicInteger();
    MethodCallHook h = null;
    try {
      h = Albatross.hookMethod(m, new MethodHookCallback() {
        @Override
        public boolean beforeCall(CallFrame frame) {
          calls.incrementAndGet();
          return true;
        }
      });
      check(h != null, "缓存里残留死句柄时 hookMethod 返回 null");
      check(h != dead, "不能把已失效的句柄返回给调用方");
      check(handles.get(m) == h, "死条目应被摘除并换成新的活句柄");
      int r = new Base().churnTarget(1);
      check(r == 3, "churnTarget(1) 结果=" + r + "（应为 1+2）");
      check(calls.get() == 1, "重新安装后的回调未被分发：calls=" + calls.get());
    } finally {
      handles.remove(m, dead); // 旧实现抛异常时也要把静止化的死条目清掉
      if (h != null)
        h.unHook();
    }
  }

  public static void test() throws Exception {
    TestRunner.run("invokeOriginalDispatchAndResidualKey",
        DynamicHookPassthroughTest::testInvokeOriginalDispatchAndResidualKey);
    TestRunner.run("churnDuringInvokeOriginal",
        DynamicHookPassthroughTest::testChurnDuringInvokeOriginal);
    TestRunner.run("hookUnhookChurnNoDeadHandle",
        DynamicHookPassthroughTest::testHookUnhookChurnNoDeadHandle);
    TestRunner.run("deadHandleLeftInCache",
        DynamicHookPassthroughTest::testDeadHandleLeftInCache);
  }
}
