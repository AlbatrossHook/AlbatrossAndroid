package qing.albatross.demo;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import qing.albatross.nativehook.Stalker;
import qing.albatross.nativehook.StalkerConfig;
import qing.albatross.nativehook.StalkerEvent;
import qing.albatross.nativehook.StalkerEventListener;
import qing.albatross.nativehook.StalkerFollowHandle;

/**
 * stalker 追踪窗口(定时/事件数上限)验证:
 * 用例 1 defaults: 未显式设置时窗口为 60s 兜底;
 * 用例 2 timeout: followFunction 到点自动停止(停止原因 timeout + STOPPED 标记事件),
 *                 解除武装后不再产生事件, setTimeout 可重新开窗;
 * 用例 3 maxEvents: 事件数上限自动停止(停止原因 max_events)。
 */
public class StalkerTimeoutTest {

  static native int longFunction(int loops);

  static native long longAddress();

  /** 插桩执行下远超窗口; 裸跑在毫秒级, 超时后剩余循环回到 native 执行 */
  static final int LOOPS = 1500000;

  /** 事件统计: STOPPED 标记事件不计入执行事件数 */
  static final class Stats implements StalkerEventListener {
    final AtomicInteger events = new AtomicInteger();
    final AtomicInteger stoppedReason = new AtomicInteger(-1);
    final AtomicBoolean stopped = new AtomicBoolean();

    @Override
    public void onEvents(java.util.List<StalkerEvent> batch) {
      for (StalkerEvent event : batch) {
        if (event.isStopped()) {
          stoppedReason.set(event.stopReason());
          stopped.set(true);
        } else {
          events.incrementAndGet();
        }
      }
    }
  }

  static void check(boolean cond, String message) {
    if (!cond)
      throw new AssertionError(message);
  }

  /* 等设备侧事件全部投递完（"投递安静"）：子用例结束时投递队列里往往还有积压，
   * 下一个子用例的 listener 会收到上一个用例的 STOPPED 旧标记 ——
   * 表现就是 "stop reason should be max_events, got 1"（1=timeout，上一用例的原因）。
   * 2026-10-15 在真机 34e9af7b 上全量套件里稳定复现（单跑该类必过）。 */
  static void drainQuiet(Stats stats, long settleMs) throws InterruptedException {
    long last = stats.events.get();
    long quietSince = 0;
    long deadline = System.nanoTime() + 8_000_000_000L;
    while (System.nanoTime() < deadline) {
      Thread.sleep(20);
      long now = stats.events.get();
      if (now == last) {
        if (quietSince == 0)
          quietSince = System.nanoTime();
        else if (System.nanoTime() - quietSince >= settleMs * 1_000_000L)
          return;
      } else {
        quietSince = 0;
        last = now;
      }
    }
  }

  static void waitStopped(Stats stats, long timeoutMs) throws InterruptedException {
    /* 用 nanoTime（可运行时间）而不是墙钟：真机挂起时墙钟照走会把预算吃掉 ——
     * */
    long deadline = System.nanoTime() + timeoutMs * 1_000_000L;
    while (System.nanoTime() < deadline) {
      if (stats.stopped.get())
        return;
      Thread.sleep(10);
    }
  }

  public static void test() throws Exception {
    TestRunner.run("defaults", StalkerTimeoutTest::testDefaults);
    TestRunner.run("timeout", StalkerTimeoutTest::testTimeout);
    TestRunner.run("maxEvents", StalkerTimeoutTest::testMaxEvents);
  }

  static void testDefaults() {
    StalkerConfig config = new StalkerConfig();
    check(config.timeoutMs == 60000, "default window should be 60s, got " + config.timeoutMs);
    check(config.maxEvents == 0, "maxEvents should default to 0");
  }

  static void testTimeout() throws Exception {
    Stats stats = new Stats();
    /* 窗口取 100ms: 停止事件排在"窗口期内产生的事件"之后, 投递这些事件才是本用例的
     * 耗时大头(300ms 窗口实测要 ~7s 才等到 STOPPED); 窗口语义与 300ms 完全一致。 */
    StalkerConfig config = new StalkerConfig().call(true).ret(true).timeout(100);
    config.eventListener = stats;

    StalkerFollowHandle handle = Stalker.followFunction(longAddress(), config);
    check(handle != null, "followFunction returned null");

    /* 反复调用目标直到窗口触发(不依赖"一次大循环恰好跑过窗口时长")。
     * 预算用 nanoTime（挂起不吃预算）、上限放宽（慢机上投递 STOPPED 本身可能要几秒）。 */
    long deadline = System.nanoTime() + 15_000_000_000L;
    while (!stats.stopped.get() && System.nanoTime() < deadline)
      longFunction(LOOPS); /* 返回值会整数溢出, 不参与断言 */

    /* 窗口在函数执行期间到期: STOPPED 标记事件 + 原因 timeout */
    waitStopped(stats, 8000);
    check(stats.stopped.get(), "no STOPPED event within 8s (timeout window did not fire)");
    check(stats.stoppedReason.get() == StalkerEvent.REASON_TIMEOUT,
        "stop reason should be timeout, got " + stats.stoppedReason.get()
            + " (events=" + stats.events.get() + ", native_events=" + Stalker.getEventCount() + ")");
    check(stats.events.get() > 0, "no events captured before timeout");
    check(Stalker.getStopReason() == StalkerEvent.REASON_TIMEOUT,
        "Stalker.getStopReason() should be timeout, got " + Stalker.getStopReason());
    check(Stalker.getEventCount() > 0, "Stalker.getEventCount() should be > 0");

    /*
     * 解除武装 + 断事件流: 用 native 侧计数判定(投递队列里可能还有到期前的积压,
     * 投递计数会继续涨, 那是延迟不是新事件)
     */
    long nativeBefore = Stalker.getEventCount();
    check(nativeBefore > 0, "native event count should be > 0, got " + nativeBefore);
    longFunction(16);
    Thread.sleep(150);
    check(Stalker.getEventCount() == nativeBefore,
        "native events after timeout: " + nativeBefore + " -> " + Stalker.getEventCount());

    /* 重新开窗: 同一 hook 直接恢复可用, 停止原因复位, 计数按新窗口重算 */
    Stalker.setTimeout(20000);
    check(Stalker.getStopReason() == StalkerEvent.REASON_NONE,
        "stop reason should be reset after setTimeout");
    longFunction(16);
    Thread.sleep(150);
    check(Stalker.getEventCount() > 0, "no events after re-arm");

    /* 收尾等投递安静：不然本用例的 STOPPED 旧标记会漏给下一个用例 */
    drainQuiet(stats, 300);
    handle.unhook();
  }

  static void testMaxEvents() throws Exception {
    Stats stats = new Stats();
    /* 不限时 + 事件数上限 500: 谁先到谁触发, 这里只验证上限 */
    StalkerConfig config = new StalkerConfig().call(true).ret(true).timeout(0).maxEvents(500);
    config.eventListener = stats;

    StalkerFollowHandle handle = Stalker.followFunction(longAddress(), config);
    check(handle != null, "followFunction returned null");

    long deadline = System.nanoTime() + 15_000_000_000L;
    while (!stats.stopped.get() && System.nanoTime() < deadline)
      longFunction(LOOPS);

    waitStopped(stats, 8000);
    check(stats.stopped.get(), "no STOPPED event within 8s (max events did not fire)");
    check(stats.stoppedReason.get() == StalkerEvent.REASON_MAX_EVENTS,
        "stop reason should be max_events, got " + stats.stoppedReason.get()
            + " (events=" + stats.events.get() + ", native_events=" + Stalker.getEventCount() + ")");
    check(stats.events.get() >= 500, "events should reach the cap, got " + stats.events.get());

    /* 解除武装 + 断事件流: native 计数不再增长(见 timeout 用例里关于投递积压的说明) */
    long nativeBefore = Stalker.getEventCount();
    check(nativeBefore >= 500, "native events should reach the cap, got " + nativeBefore);
    longFunction(16);
    Thread.sleep(150);
    check(Stalker.getEventCount() == nativeBefore,
        "native events after max events stop: " + nativeBefore + " -> " + Stalker.getEventCount());

    drainQuiet(stats, 300);
    handle.unhook();
    Stalker.setMaxEvents(0);
  }
}
