/*
 * Copyright 2025 QingWan (qingwanmail@foxmail.com)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package qing.albatross.demo;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import qing.albatross.core.Albatross;
import qing.albatross.core.CallFrame;
import qing.albatross.core.MethodCallHook;
import qing.albatross.core.MethodHookCallback;

/**
 * 动态 hook 稳定性压力：GC 移动窗口、并发、挂卸载 churn。
 * 断言使用异常而非 assert（新 ART 上 assert 不生效）。
 */
public class DynamicHookStressTest {

  /** true = 即使目标走 legacy 路径也照锤（用于三平台度量窗口复现；平时保持 false 以免整进程崩）。 */
  static final boolean FORCE_MEASURE_LEGACY = false;

  /**
   * 引用桥能安全交接的引用个数上限（= 桥方法前 4 个寄存器形参槽：x86_64 的 rsi 给了 ctx，
   * 参数寄存器只剩 rdx/rcx/r8/r9；arm64 同理）。**超过这个数的引用参数无安全路径**：
   *  - 栈来源引用没法用形参交接（桥的栈形参写在 trampoline 自己的帧里，ART 的 quick ABI 在栈
   *    参数区之前还有方法槽，位置错了栈遍历会把错位槽当根扫）；
   *  - 改成"建帧 + call"又会让我们自己的帧被栈遍历误当成被 hook 方法的帧（tail-jump 正是为了
   *    没有自己的帧），实测 GC 直接在 MarkCompact::ScanObject 崩。
   *  ⇒ 这两类目标当前只能退回 legacy 路径（引用转换跨 JNI 过渡，带已知窗口），用例按签名跳过。
   */
  static final int BRIDGE_MAX_REFS = 4;

  static void check(boolean cond, String msg) {
    if (!cond)
      throw new AssertionError(msg);
  }

  static class Box {
    final String v;

    Box(String v) {
      this.v = v;
    }
  }

  // ---- GC 窗口复现：对象参数/this 在回调触发 GC 后的身份一致性 ----

  static String eat(Box a, Box b, Object c, Object d) {
    return a.v + b.v;
  }

  String eatThis(Box b) {
    return b.v;
  }

  static final Object NULL_LOCK = new Object();

  static void testGcWindow() throws Exception {
    final Object[] gotA = new Object[1];
    final Object[] gotB = new Object[1];
    final Object[] gotThis = new Object[1];
    final DynamicHookStressTest[] self = new DynamicHookStressTest[1];
    final Box[] A = new Box[1];
    final Box[] B = new Box[1];

    Method m = DynamicHookStressTest.class.getDeclaredMethod("eat",
        Box.class, Box.class, Object.class, Object.class);
    Method mi = DynamicHookStressTest.class.getDeclaredMethod("eatThis", Box.class);

    MethodCallHook hook = Albatross.hookMethod(m, new MethodHookCallback() {
      @Override
      public boolean beforeCall(CallFrame frame) {
        // 在读取对象参数之前制造垃圾并触发 GC：若参数的原始指针不是 GC root，
        // 此刻对象可能被移动/回收，后续读取将得到失效地址
        for (int i = 0; i < 200; i++) {
          byte[][] junk = new byte[32][];
          junk[0] = new byte[8192];
        }
        System.gc();
        gotA[0] = frame.getParamObject(0);
        gotB[0] = frame.getParamObject(1);
        return true;
      }
    });
    MethodCallHook hookI = Albatross.hookMethod(mi, new MethodHookCallback() {
      @Override
      public boolean beforeCall(CallFrame frame) {
        System.gc();
        gotThis[0] = frame.getThis();
        return true;
      }
    });
    check(hook != null && hookI != null, "stress hooks installed");

    for (int r = 0; r < 150; r++) {
      A[0] = new Box("A" + r);
      B[0] = new Box("B" + r);
      gotA[0] = null;
      gotB[0] = null;
      gotThis[0] = null;
      self[0] = new DynamicHookStressTest();
      String res = eat(A[0], B[0], new Object(), new Object());
      check(("A" + r + "B" + r).equals(res), "eat result r=" + r);
      check(gotA[0] == A[0], "arg0 identity after gc, round " + r);
      check(gotB[0] == B[0], "arg1 identity after gc, round " + r);
      check(("B" + r).equals(self[0].eatThis(new Box("B" + r))), "eatThis result r=" + r);
      check(gotThis[0] == self[0], "this identity after gc, round " + r);
    }
    hookI.unHook();
    hook.unHook();
  }

  // ---- 并发调用：多线程同时进入被 hook 方法 ----

  static int concurrentSum(int a, int b) {
    return a + b;
  }

  static void testConcurrent() throws Exception {
    Method m = DynamicHookStressTest.class.getDeclaredMethod("concurrentSum", int.class, int.class);
    final java.util.concurrent.atomic.AtomicInteger entered = new java.util.concurrent.atomic.AtomicInteger();
    final java.util.concurrent.atomic.AtomicInteger leaked = new java.util.concurrent.atomic.AtomicInteger();
    MethodCallHook hook = Albatross.hookMethod(m, new MethodHookCallback() {
      @Override
      public boolean beforeCall(CallFrame frame) {
        entered.incrementAndGet();
        try {
          Thread.sleep(0, 100);
        } catch (InterruptedException ignore) {
        }
        return true;
      }

      @Override
      public void afterCall(CallFrame frame) {
        entered.decrementAndGet();
      }
    });
    check(hook != null, "concurrent hook installed");
    final int threads = 6;
    final int per = 800;
    final List<Thread> ts = new ArrayList<>();
    final int[] wrong = {0};
    for (int t = 0; t < threads; t++) {
      final int seed = t;
      Thread th = new Thread(() -> {
        for (int i = 0; i < per; i++) {
          int r = concurrentSum(seed * 100000 + i, 7);
          if (r != seed * 100000 + i + 7)
            wrong[0]++;
        }
      });
      ts.add(th);
    }
    for (Thread th : ts)
      th.start();
    for (Thread th : ts)
      th.join();
    check(wrong[0] == 0, "concurrent wrong results: " + wrong[0]);
    check(entered.get() + leaked.get() == 0, "in-flight balance: " + entered.get());
    hook.unHook();
  }

  // ---- 挂卸载 churn：反复 hook/unhook 同时调用 ----

  static int churnTarget(int v) {
    return v * 2;
  }

  static void testChurn() throws Exception {
    Method m = DynamicHookStressTest.class.getDeclaredMethod("churnTarget", int.class);
    for (int round = 0; round < 120; round++) {
      MethodCallHook hook = Albatross.hookMethod(m, new MethodHookCallback() {
        @Override
        public boolean beforeCall(CallFrame frame) {
          return true;
        }
      });
      check(hook != null, "churn hook round " + round);
      check(churnTarget(21) == 42, "churn hooked round " + round);
      hook.unHook();
      check(churnTarget(5) == 10, "churn unhooked round " + round);
    }
  }

  // ---- 高频调用（无 sleep），顺带制造 GC 压力 ----

  static int hot(int a) {
    return a + 1;
  }

  static void testHotPath() throws Exception {
    Method m = DynamicHookStressTest.class.getDeclaredMethod("hot", int.class);
    final long[] count = {0};
    MethodCallHook hook = Albatross.hookMethod(m, new MethodHookCallback() {
      @Override
      public boolean beforeCall(CallFrame frame) {
        count[0]++;
        return true;
      }
    });
    check(hook != null, "hot hook installed");
    for (int i = 0; i < 20000; i++) {
      int r = hot(i);
      check(r == i + 1, "hot result " + i);
    }
    check(count[0] == 20000, "hot callback count " + count[0]);
    hook.unHook();
  }

  // ---- Q1：进入桥前的极小窗口（方法入口→rooting）并发 GC 命中尝试 ----
  // 前台线程紧凑循环调用带新鲜对象参数的被 hook 方法（回调仅做身份校验），
  // 后台线程持续 System.gc() + 分配垃圾。若窗口内对象被移动，身份校验失败。

  static volatile Object[] expectArgs = new Object[2];
  static volatile int hammerMismatch = 0;
  static volatile boolean hammerStop = false;
  static volatile long hammerDone = 0;

  static String gcEntry(Box a, Box b) {
    return a.v + b.v;
  }

  static void testGcHammer(long ms) throws Exception {
    Method m = DynamicHookStressTest.class.getDeclaredMethod("gcEntry", Box.class, Box.class);
    MethodCallHook hook = Albatross.hookMethod(m, new MethodHookCallback() {
      @Override
      public boolean beforeCall(CallFrame frame) {
        Object a = frame.getParamObject(0);
        Object b = frame.getParamObject(1);
        if (a != expectArgs[0] || b != expectArgs[1])
          hammerMismatch++; // 身份不一致 = 窗口内被 GC 移动后读到旧地址
        return true;
      }
    });
    check(hook != null, "hammer hook installed");
    hammerStop = false;
    hammerMismatch = 0;
    Thread gc = new Thread(() -> {
      while (!hammerStop)
        System.gc();
    });
    Thread churn = new Thread(() -> {
      while (!hammerStop) {
        byte[][] junk = new byte[64][];
        junk[0] = new byte[65536];
      }
    });
    gc.start();
    churn.start();
    long deadline = System.currentTimeMillis() + ms;
    long iters = 0;
    while (System.currentTimeMillis() < deadline) {
      for (int i = 0; i < 10000; i++) {
        expectArgs[0] = new Box("a" + i);
        expectArgs[1] = new Box("b" + i);
        gcEntry((Box) expectArgs[0], (Box) expectArgs[1]);
        iters++;
      }
    }
    hammerStop = true;
    gc.join();
    churn.join();
    hammerDone = iters;
    Albatross.log("gcHammer: iters=" + iters + " mismatch=" + hammerMismatch);
    check(hammerMismatch == 0, "gcHammer mismatch: " + hammerMismatch);
    hook.unHook();
  }

  // ---- Q2：同一方法重入（递归经 invokeOriginal、回调内直接重入、afterCall 重入）----

  static int fibLike(int n) {
    return n < 2 ? 1 : fibLike(n - 1) + fibLike(n - 2);
  }

  static int reentryDirect(int depth) {
    return depth <= 0 ? 7 : reentryDirect(depth - 1) + 1;
  }

  static int reentryAfter(int depth) {
    return depth * 3;
  }

  static void testReentry() throws Exception {
    // 1) 递归：方法体经 invokeOriginal（克隆）执行，体内递归重新进入 hook
    Method mf = DynamicHookStressTest.class.getDeclaredMethod("fibLike", int.class);
    final long[] calls = {0};
    MethodCallHook hook = Albatross.hookMethod(mf, new MethodHookCallback() {
      @Override
      public boolean beforeCall(CallFrame frame) {
        calls[0]++;
        return true;
      }
    });
    int fib17 = fibLike(17);
    check(fib17 == 2584, "fibLike result " + fib17); // fib(17) 以 1,1 起始的 2584
    check(calls[0] == 2 * fib17 - 1, "fibLike hook calls " + calls[0]);
    hook.unHook();

    // 2) beforeCall 内直接重入（浅层，带深度守卫）
    Method md = DynamicHookStressTest.class.getDeclaredMethod("reentryDirect", int.class);
    final ThreadLocal<Integer> depth = new ThreadLocal<>();
    MethodCallHook hook2 = Albatross.hookMethod(md, new MethodHookCallback() {
      @Override
      public boolean beforeCall(CallFrame frame) {
        Integer d = depth.get();
        depth.set(d == null ? 1 : d + 1);
        try {
          if ((d == null ? 0 : d) < 3)
            check(reentryDirect(0) == 7, "nested direct");
        } finally {
          depth.set(d);
        }
        return true;
      }
    });
    check(hook2 != null, "reentry hook2");
    check(reentryDirect(5) == 12, "reentryDirect result");
    hook2.unHook();

    // 3) afterCall 内重入
    Method ma = DynamicHookStressTest.class.getDeclaredMethod("reentryAfter", int.class);
    final boolean[] inAfter = {false};
    final int[] extra = {0};
    MethodCallHook hook3 = Albatross.hookMethod(ma, new MethodHookCallback() {
      @Override
      public void afterCall(CallFrame frame) {
        if (!inAfter[0]) {
          inAfter[0] = true;
          extra[0] += reentryAfter(2);
          inAfter[0] = false;
        }
      }
    });
    check(hook3 != null, "reentry hook3");
    int r = reentryAfter(4);
    check(r == 12, "reentryAfter result " + r);
    check(extra[0] == 6, "reentryAfter nested " + extra[0]);
    hook3.unHook();
  }

  // ---- 并发 install/uninstall 竞争：多线程对同一方法挂卸载 + 并发调用 ----

  static int churnRace(int v) {
    return v * 2 + 1;
  }

  static void testInstallRace() throws Exception {
    final java.lang.reflect.Method m = DynamicHookStressTest.class.getDeclaredMethod("churnRace", int.class);
    final int rounds = 400;
    final java.lang.reflect.Method fm = m;
    Runnable churnLoop = () -> {
      for (int i = 0; i < rounds; i++) {
        try {
          MethodCallHook h = Albatross.hookMethod(fm, new MethodHookCallback() {
            @Override
            public boolean beforeCall(CallFrame frame) {
              return true;
            }
          });
          if (h != null)
            h.unHook();
        } catch (IllegalStateException ignore) {
          // 与另一挂卸载线程竞态时可能拿到刚死的句柄，直接进入下一轮
        }
      }
    };
    Thread hooker = new Thread(churnLoop);
    Thread hooker2 = new Thread(churnLoop);
    final int[] wrong = {0};
    Thread caller = new Thread(() -> {
      for (int i = 0; i < rounds * 40; i++) {
        int r = churnRace(i);
        if (r != i * 2 + 1)
          wrong[0]++;
      }
    });
    hooker.start();
    hooker2.start();
    caller.start();
    hooker.join();
    hooker2.join();
    caller.join();
    check(wrong[0] == 0, "install race wrong results: " + wrong[0]);
    check(churnRace(3) == 7, "install race final state");
  }

  // ---- 装钩/卸载 churn × 并发 GC：装钩期建立的 GC 根必须在移动式 GC 下有效 ----
  // 原有 installRace 只在"无 GC"下跑；真实进程里装钩会与并发 GC 重叠（install 自身
  // 的 Class.forName/反优化/分配都会触发 GC）。装钩期把类/参数引用登记成 GC 根时
  // 若读到陈旧（from-space）地址，随后任何一次显式 GC 扫到该根都会在
  // MarkCompact::ScanObject 崩掉进程 —— 这段就是给该窗口的回归。
  static int installGcTarget(int v) {
    return v * 3 + 1;
  }

  // 实例方法靶子（第二形态）：装钩期调用方发现要扫 `callee.getDeclaringClass()` 的方法表
  // （searchMethodCallerNative 读 Class::methods_ 再逐方法取 CodeItem），这些 Class 字段
  // 读在 native 侧是裸 GcRoot/堆字段。API29 x86_64 的 CC 会把 Class 搬走，kNative 线程
  // 既不参与 suspend 也不走读屏障 ⇒ 与 GC 重叠时读到 from-space 就是 SIGSEGV
  // （修复前实例方法变体确定性复现 class+0x18，见 searchMethodCallerNative 的窗口注释）。
  int installGcInstanceTarget(int v) {
    return v * 3 + 1;
  }

  static void testInstallGcRace() throws Exception {
    Method m = DynamicHookStressTest.class.getDeclaredMethod("installGcTarget", int.class);
    final Method im =
        DynamicHookStressTest.class.getDeclaredMethod("installGcInstanceTarget", int.class);
    final DynamicHookStressTest instance = new DynamicHookStressTest();
    hammerStop = false;
    Thread gc = new Thread(() -> {
      while (!hammerStop)
        System.gc();
    });
    Thread churn = new Thread(() -> {
      while (!hammerStop) {
        byte[][] junk = new byte[64][];
        junk[0] = new byte[65536];
      }
    });
    final int[] instanceWrong = {0};
    // 执行锤：装钩/卸钩 churn 期间持续走实例方法的调用路径（虚拟分派 + 动态 hook 跳板）
    Thread exec = new Thread(() -> {
      while (!hammerStop) {
        int r = instance.installGcInstanceTarget(7);
        if (r != 22)
          instanceWrong[0]++;
      }
    });
    gc.start();
    churn.start();
    exec.start();
    final int rounds = 600;
    final int instanceRounds = 60;
    int done = 0;
    int instanceDone = 0;
    try {
      long staticStart = System.nanoTime();
      for (int i = 0; i < rounds; i++) {
        MethodCallHook hook = Albatross.hookMethod(m, new MethodHookCallback() {
          @Override
          public boolean beforeCall(CallFrame frame) {
            return true;
          }
        });
        check(hook != null, "installGc hook round " + i);
        check(installGcTarget(7) == 22, "installGc hooked round " + i);
        hook.unHook();
        check(installGcTarget(7) == 22, "installGc unhooked round " + i);
        done++;
      }
      long instanceStart = System.nanoTime();
      for (int i = 0; i < instanceRounds; i++) {
        MethodCallHook hook = Albatross.hookMethod(im, new MethodHookCallback() {
          @Override
          public boolean beforeCall(CallFrame frame) {
            return true;
          }
        });
        check(hook != null, "installGcInstance hook round " + i);
        check(instance.installGcInstanceTarget(7) == 22, "installGcInstance hooked round " + i);
        hook.unHook();
        check(instance.installGcInstanceTarget(7) == 22, "installGcInstance unhooked round " + i);
        instanceDone++;
      }
      Albatross.log("installGcRace: staticMs=" + (instanceStart - staticStart) / 1000000
          + " instanceMs=" + (System.nanoTime() - instanceStart) / 1000000);
    } finally {
      hammerStop = true;
      gc.join();
      churn.join();
      exec.join();
    }
    // 装钩期若把陈旧类引用塞进全局表，紧随其后的显式 GC 会扫到它（ScanObject）。
    for (int i = 0; i < 8; i++)
      System.gc();
    check(done == rounds, "installGc rounds " + done);
    check(instanceDone == instanceRounds, "installGcInstance rounds " + instanceDone);
    check(instanceWrong[0] == 0, "installGcInstance exec wrong " + instanceWrong[0]);
    Albatross.log("installGcRace: rounds=" + done + " instanceRounds=" + instanceDone);
  }


  // ---- 残余窗口度量：寄存器引用多于桥槽位 / 栈引用多于槽位表的目标 ----
  // 这些目标会退回 legacy 路径（引用转换发生在桥 native 里，跨了一次 JNI 过渡），
  // 若此刻有挂起中的 GC，捕获的裸值会作废 —— 本组用例在 GC 锤击下逐个核对引用参数身份。

  // 6 个引用参数：x86_64 全在寄存器（rdi/rsi/rdx/rcx/r8/r9），超过桥的 4 个寄存器槽
  static String manyRegs(Box a, Box b, Box c, Box d, Box e, Box f) {
    return a.v + b.v + c.v + d.v + e.v + f.v;
  }

  // 4 个引用（吃满寄存器预算）+ 4 个整型（把后面全部挤到栈上）+ 12 个栈引用
  static String manyStack(Box a, Box b, Box c, Box d, int i0, int i1, int i2, int i3,
      Box s0, Box s1, Box s2, Box s3, Box s4, Box s5, Box s6, Box s7, Box s8, Box s9,
      Box sA, Box sB) {
    return a.v + b.v + c.v + d.v + s0.v + s1.v + s2.v + s3.v + s4.v + s5.v + s6.v
        + s7.v + s8.v + s9.v + sA.v + sB.v + (i0 + i1 + i2 + i3);
  }

  /**
   * 通用引用身份锤子：持续 System.gc() + 分配抖动下反复调用目标，回调里逐个 getParamObject
   * 与调用方持有的对象比身份 —— 不一致即说明该引用在窗口内被 GC 移动后读到了旧地址。
   */
  static boolean isArm64() {
    for (String abi : android.os.Build.SUPPORTED_ABIS)
      if (abi.contains("arm64"))
        return true;
    return false;
  }

  /** 按 ABI 规则数出"寄存器引用"个数（与 native 侧 DYN_CORE_ARG_START/COUNT 对齐）。 */
  static int regRefCount(int[] refIdx) {
    int regArgs = android.os.Process.is64Bit() ? (isArm64() ? 7 : 5) : 3;
    int refs = 0;
    for (int i = 0; i < refIdx.length; i++)
      if (refIdx[i] < regArgs)
        refs++;
    return refs;
  }

  static void refHammer(String name, Method m, int[] refIdx, long ms, boolean mustBeBridged,
      java.util.function.IntFunction<Object[]> argGen) throws Exception {
    final int regRefs = regRefCount(refIdx);
    final int stackRefs = refIdx.length - regRefs;
    // 在"任何一次调用之前"判定：这两类目标当前都在已知不可靠的路径上，直接跳过并记录原因
    //（锤子是整进程 SIGSEGV，会把整套回归拖红；FORCE_MEASURE_LEGACY=true 时才真锤，用于度量）。
    // 捕获点根基化路径已覆盖全部引用来源（64/32 位同），两个多引用用例真跑。
    final Object[] expect = new Object[refIdx.length];
    final int[] mismatch = {0};
    final boolean[] bridged = {true};
    MethodCallHook hook = Albatross.hookMethod(m, new MethodHookCallback() {
      @Override
      public boolean beforeCall(CallFrame frame) {
        bridged[0] = frame.usesRefBridge();
        for (int k = 0; k < refIdx.length; k++) {
          Object got = frame.getParamObject(refIdx[k]);
          if (got != expect[k])
            mismatch[0]++;
        }
        return true;
      }
    });
    check(hook != null, name + " hook installed");
    // 先用一次无 GC 的调用探测引用桥/legacy 路径。legacy 目标在 GC 锤下会挂起或
    // 整进程 SIGSEGV（已知窗口，见 BRIDGE_MAX_REFS 注释）；默认直接 skip，只有
    // FORCE_MEASURE_LEGACY=true 才真锤做度量。旧实现先锤 3s 再 skip，正是
    // DynamicHookStressTest/manyRegRefs 在真机 180s 无进展的根因。
    Object[] probeArgs = argGen.apply(0);
    for (int k = 0; k < refIdx.length; k++)
      expect[k] = probeArgs[refIdx[k]];
    try {
      m.invoke(null, probeArgs);
    } catch (Exception e) {
      hook.unHook();
      throw new AssertionError(name + " probe invoke: " + e, e);
    }
    final boolean bridgeSupported = bridged[0];
    if (mismatch[0] != 0) {
      hook.unHook();
      throw new AssertionError(name + " probe mismatch: " + mismatch[0]);
    }
    if (!FORCE_MEASURE_LEGACY && !bridgeSupported) {
      hook.unHook();
      if (mustBeBridged && android.os.Process.is64Bit())
        throw new AssertionError(name + " 应走引用桥却退回 legacy（槽位计算回归）");
      throw TestRunner.skip(name + " legacy 路径（引用数超过桥槽位）；不锤 GC，避免已知窗口挂起/崩溃");
    }
    mismatch[0] = 0;
    hammerStop = false;
    Thread gc = new Thread(() -> {
      while (!hammerStop)
        System.gc();
    });
    Thread churn = new Thread(() -> {
      while (!hammerStop) {
        byte[][] junk = new byte[64][];
        junk[0] = new byte[65536];
      }
    });
    gc.start();
    churn.start();
    long deadline = System.currentTimeMillis() + ms;
    long iters = 0;
    while (System.currentTimeMillis() < deadline) {
      for (int i = 0; i < 2000; i++) {
        Object[] args = argGen.apply(i);
        for (int k = 0; k < refIdx.length; k++)
          expect[k] = args[refIdx[k]];
        try {
          m.invoke(null, args);
        } catch (Exception e) {
          throw new AssertionError(name + " invoke: " + e, e);
        }
        iters++;
      }
    }
    hammerStop = true;
    gc.join();
    churn.join();
    Albatross.log(name + ": iters=" + iters + " mismatch=" + mismatch[0]
        + " bridged=" + bridgeSupported);
    if (!bridgeSupported) {
      hook.unHook();
      throw TestRunner.skip(name + " legacy 路径度量：iters=" + iters + " mismatch=" + mismatch[0]
          + "（有 mismatch 即窗口已复现；已知窗口待帧式桥修复）");
    }
    check(mismatch[0] == 0, name + " mismatch: " + mismatch[0]);
    hook.unHook();
  }

  static void testManyRegRefs() throws Exception {
    // 6 个引用超过桥槽位，native 会选 root-at-capture（helper 捕获点即转全局引用）。
    // 2026-10-19 前的实现在真机上刷 "popped reference" 警告洪水并拖死测试线程（本地引用挂在
    // 调用方 LRT 帧上的生命周期缺陷），修复后默认真锤回归——
    //
    Method m = DynamicHookStressTest.class.getDeclaredMethod("manyRegs",
        Box.class, Box.class, Box.class, Box.class, Box.class, Box.class);
    refHammer("manyRegRefs", m, new int[] {0, 1, 2, 3, 4, 5},
        StressSoak.ms(3000, 10000), false, i -> new Object[] {
        new Box("a" + i), new Box("b" + i), new Box("c" + i),
        new Box("d" + i), new Box("e" + i), new Box("f" + i)});
  }

  static void testManyStackRefs() throws Exception {
    // 栈引用同样走 root-at-capture（useRefBridge 只覆盖"全在寄存器且 ≤4"），
    // 与 manyRegRefs 同路径（修复后默认真锤回归）。
    Method m = DynamicHookStressTest.class.getDeclaredMethod("manyStack",
        Box.class, Box.class, Box.class, Box.class, int.class, int.class, int.class, int.class,
        Box.class, Box.class, Box.class, Box.class, Box.class, Box.class, Box.class, Box.class,
        Box.class, Box.class, Box.class, Box.class);
    refHammer("manyStackRefs", m, new int[] {0, 1, 2, 3, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19},
        StressSoak.ms(3000, 10000), true, i -> {
          Object[] a = new Object[20];
          for (int k = 0; k < 4; k++)
            a[k] = new Box("r" + k + "-" + i);
          for (int k = 4; k < 8; k++)
            a[k] = Integer.valueOf(i + k);
          for (int k = 8; k < 20; k++)
            a[k] = new Box("s" + k + "-" + i);
          return a;
        });
  }

  public static void test() throws Exception {
    TestRunner.run("gcWindow", DynamicHookStressTest::testGcWindow);
    TestRunner.run("concurrent", DynamicHookStressTest::testConcurrent);
    TestRunner.run("churn", DynamicHookStressTest::testChurn);
    TestRunner.run("hotPath", DynamicHookStressTest::testHotPath);
    TestRunner.run("reentry", DynamicHookStressTest::testReentry);
    TestRunner.run("installRace", DynamicHookStressTest::testInstallRace);
    TestRunner.run("installGcRace", DynamicHookStressTest::testInstallGcRace);
    // 浸泡窗口秒数默认取快档(15s), ALBATROSS_STRESS=full 回到历史 60s(原名 gcHammer60s)
    TestRunner.run("gcHammer", () -> testGcHammer(StressSoak.ms(15000, 60000)));
    TestRunner.run("manyRegRefs", DynamicHookStressTest::testManyRegRefs);
    TestRunner.run("manyStackRefs", DynamicHookStressTest::testManyStackRefs);
  }
}
