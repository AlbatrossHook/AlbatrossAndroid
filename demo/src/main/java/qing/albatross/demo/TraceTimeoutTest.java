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

import java.lang.reflect.Member;
import java.util.concurrent.atomic.AtomicInteger;

import albatross.demo.TraceTimeoutTarget;
import qing.albatross.tracker.EventType;
import qing.albatross.tracker.MethodCallContext;
import qing.albatross.tracker.OceanSinker;
import qing.albatross.tracker.OceanTracker;

/**
 * Java 方法级 trace(OceanTracker)追踪窗口(定时/事件数上限)验证:
 * 用例 1 defaults: 未显式设置时窗口为 60s 兜底, 手动停止不写停止原因;
 * 用例 2 timeout: traceMe 到点自动停止(停止原因 timeout), 之后事件不再回调;
 * 用例 3 maxEvents: 事件数上限自动停止(停止原因 max_events)。
 *
 * 靶子是 {@link TraceTimeoutTarget}(非白名单包), 事件由 CALL 回调计数。
 */
public class TraceTimeoutTest {

  /** 插桩执行下远超窗口(每次迭代 1 个 CALL 事件) */
  static final int LOOPS = 500000;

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
    /*
     * DefaultSinker 经 OceanLogger.log 输出(原生声明, 由 agent 启动时 replace 成
     * Albatross.log); 这里直调 agent 单例, 需要自己补上这一步, 否则事件回调里
     * 会抛 UnsatisfiedLinkError 把追踪顶停。
     *
     * 用 replace 的返回值判断"这一份是不是本类装的": 注入/app 进程里 agent 启动时
     * 可能已经注册过(那时 replace 返回 false / HOOK_ALREADY), 收尾绝不能去摘别人的
     * hook——只在本类真的装上时摘回原状。
     */
    java.lang.reflect.Method loggerLog =
        qing.albatross.tracker.OceanLogger.class.getDeclaredMethod("log", String.class);
    java.lang.reflect.Method defaultLog =
        qing.albatross.core.Albatross.class.getDeclaredMethod("log", String.class);
    boolean loggerOwned = false;
    try {
      loggerOwned = qing.albatross.core.Albatross.replace(loggerLog, defaultLog);
    } catch (RuntimeException e) {
      /* 与旧行为一致: 注册失败只记日志, 不让类入口直接炸 */
      qing.albatross.core.Albatross.log("TraceTimeoutTest: register OceanLogger.log failed", e);
    }
    try {
      TestRunner.run("defaults", TraceTimeoutTest::testDefaults);
      TestRunner.run("timeout", TraceTimeoutTest::testTimeout);
      TestRunner.run("maxEvents", TraceTimeoutTest::testMaxEvents);
    } finally {
      if (loggerOwned) {
        restoreLogger(loggerLog, defaultLog);
      }
    }
  }

  /**
   * 收尾把本类挂的 replace(OceanLogger.log → Albatross.log)摘掉。
   *
   * <p>不摘的话，同一进程里后续类（OceanTraceTest）对同一个 static native 再
   * replace 会拿到 {@code HOOK_FAIL}，{@code Albatross.replace} 直接抛
   * RuntimeException（它只把 HOOK_ALREADY 当"已挂"返回 false），本该走 skip 的用例
   * 变成 1ms 硬失败。java-jit 层固定 4 类同进程、本类排在 OceanTraceTest 前面，
   * OceanTraceTest 的 4 个子用例因此从来没真正跑过（实测：TraceTimeoutTest +
   * OceanTraceTest 必红，单跑 OceanTraceTest 绿，与 --jit 无关）。
   *
   * <p>best-effort：摘不掉也不影响本类判定（每个用例结束时 trace 已停、事件不再
   * 回调 OceanLogger.log）。框架侧"重复 replace 返回 HOOK_FAIL 而非 HOOK_ALREADY"
   * 的契约问题
   */
  static void restoreLogger(java.lang.reflect.Method loggerLog,
                            java.lang.reflect.Method defaultLog) {
    try {
      qing.albatross.core.Albatross.unhookMethod(loggerLog, defaultLog, null);
    } catch (Throwable ignored) {
      /* 摘不掉就保持旧行为（后续类会按 HOOK_FAIL 失败，与修复前一致） */
    }
  }


  static void testDefaults() {
    check(OceanTracker.DEFAULT_TIMEOUT_MS == 60000,
        "default window should be 60s, got " + OceanTracker.DEFAULT_TIMEOUT_MS);
    OceanTracker.setTraceTimeout(-1); /* 未显式设置 → 兜底 */
    CountingSinker sinker = new CountingSinker();
    check(OceanTracker.traceMe(sinker, EventType.CALL), "traceMe failed");
    check(OceanTracker.getTraceTimeout() == OceanTracker.DEFAULT_TIMEOUT_MS,
        "unset timeout should resolve to the 60s default, got " + OceanTracker.getTraceTimeout());
    check(OceanTracker.stopTraceMe(), "stopTraceMe failed");
    check(OceanTracker.getStopReason() == OceanTracker.REASON_NONE,
        "manual stop should keep stop_reason none, got " + OceanTracker.getStopReason());
    check(!OceanTracker.isTraceRunning(), "trace should be stopped");
  }

  static void testTimeout() {
    OceanTracker.setTraceMaxEvents(0);
    OceanTracker.setTraceTimeout(300);
    CountingSinker sinker = new CountingSinker();
    check(OceanTracker.traceMe(sinker, EventType.CALL), "traceMe failed");
    try {
      /* 已编译方法要拉回解释器才会派发事件(tryTrace 的真实流程同样如此) */
      OceanTracker.syncTrace();
      /* 反复 spin 直到窗口触发(不依赖"一次循环恰好跑过窗口时长") */
      long deadline = System.currentTimeMillis() + 5000;
      while (OceanTracker.getStopReason() == OceanTracker.REASON_NONE
          && System.currentTimeMillis() < deadline) {
        /* 每批 spin 前重新 syncTrace(): ART 会在窗口期间把入口改回 nterp 使 CALL 事件静默断流
         * (坑 */
        OceanTracker.syncTrace();
        TraceTimeoutTarget.spin(LOOPS);
      }

      /* 窗口在循环执行期间到期: 事件回调触发停止 */
      check(OceanTracker.getStopReason() == OceanTracker.REASON_TIMEOUT,
          "stop reason should be timeout, got " + OceanTracker.getStopReason()
              + " (events=" + sinker.calls.get() + ")");
      check(!OceanTracker.isTraceRunning(), "trace should be stopped by the window");
      check(!OceanTracker.isCurrentThreadTraced(), "current thread should be untraced");
      check(sinker.calls.get() > 0, "no events captured before timeout");

      /* 停止后不再回调(窗口关闭即丢弃后续事件) */
      int before = sinker.calls.get();
      TraceTimeoutTarget.spin(10000);
      check(sinker.calls.get() == before,
          "events after stop: " + before + " -> " + sinker.calls.get());
    } finally {
      if (OceanTracker.isCurrentThreadTraced())
        OceanTracker.stopTraceMe();
    }
  }

  static void testMaxEvents() {
    OceanTracker.setTraceTimeout(0); /* 不限时, 只看事件数 */
    OceanTracker.setTraceMaxEvents(200);
    CountingSinker sinker = new CountingSinker();
    check(OceanTracker.traceMe(sinker, EventType.CALL), "traceMe failed");
    try {
      OceanTracker.syncTrace();
      long deadline = System.currentTimeMillis() + 5000;
      while (OceanTracker.getStopReason() == OceanTracker.REASON_NONE
          && System.currentTimeMillis() < deadline) {
        /* 每批 spin 前重新 syncTrace(): ART 会在窗口期间把入口改回 nterp 使 CALL 事件静默断流
         * (坑 */
        OceanTracker.syncTrace();
        TraceTimeoutTarget.spin(LOOPS);
      }

      check(OceanTracker.getStopReason() == OceanTracker.REASON_MAX_EVENTS,
          "stop reason should be max_events, got " + OceanTracker.getStopReason()
              + " (events=" + sinker.calls.get() + ", window_events="
              + OceanTracker.getWindowEventCount() + ")");
      check(!OceanTracker.isTraceRunning(), "trace should be stopped by max events");
      /* 窗口计数是权威值; 投递到 sinker 的少 1(触发停止的那条事件被丢弃) */
      check(OceanTracker.getWindowEventCount() >= 200,
          "window events should reach the cap, got " + OceanTracker.getWindowEventCount());
      check(sinker.calls.get() >= 199, "delivered calls should reach the cap, got " + sinker.calls.get());

      int before = sinker.calls.get();
      TraceTimeoutTarget.spin(10000);
      check(sinker.calls.get() == before, "events after max events stop");
    } finally {
      if (OceanTracker.isCurrentThreadTraced())
        OceanTracker.stopTraceMe();
      /* 复位全局设置, 避免污染后续用例 */
      OceanTracker.setTraceTimeout(-1);
      OceanTracker.setTraceMaxEvents(0);
    }
  }
}
