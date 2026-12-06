package qing.albatross.demo;

import android.os.Process;
import android.os.SystemClock;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Field;

import qing.albatross.core.Albatross;

/**
 * {@code Process.myProcessName()} per-instance 投影的设备用例。
 *
 * <p>覆盖 host 单测跑不了的正向腿：真装钩 + override 开/关下的实际返回值，以及红线断言
 * （投影不触碰 {@code Process.setArgV0} → /proc/self/cmdline 全程不变）。
 *
 * <p>运行：广播 RUN_TEST（class=ProcessNameProjectionTest），宿主 init Albatross 后执行；
 * 不是 app 进程（例如无 ActivityThread 的原生宿主）时整类 SKIP。
 * hook 状态/override 字段经反射读（demo 与 core 不同包，测试态成员是包私有）。
 */
public class ProcessNameProjectionTest {

  private static final String GUEST_NAME = "qing.albatross.demo.guest";

  public static void test() throws Throwable {
    if (android.os.Build.VERSION.SDK_INT < 33) {
      throw new TestRunner.SkipException("myProcessName is API 33+, sdk=" + android.os.Build.VERSION.SDK_INT);
    }
    // 正向腿要求绑定完成的 app 进程：宿主进程名是 native 包装层（ActivityThread
    // currentProcessName 的备份）读出的真值；原生宿主没有
    // ActivityThread，返回 null → 宿主真值/fail-open 断言无从比较，整类 SKIP。
    // 不用 Process.myProcessName() 判环境：它正是被投影的方法，装钩后读坏会被掩盖成 skip。
    resetOverride();
    String host = Albatross.currentProcessName();
    if (host == null || host.isEmpty()) {
      throw new TestRunner.SkipException("无 app 进程身份（ActivityThread.currentProcessName 为空：原生宿主不是 app 进程）");
    }

    TestRunner.run("presetOverrideOffFailsOpen", ProcessNameProjectionTest::presetOverrideOffFailsOpen);
    TestRunner.run("overrideOnProjectsName", ProcessNameProjectionTest::overrideOnProjectsName);
    TestRunner.run("overrideClearedFailsOpenWithHookInstalled", ProcessNameProjectionTest::overrideClearedFailsOpenWithHookInstalled);
    TestRunner.run("overrideEmptyMeansFallback", ProcessNameProjectionTest::overrideEmptyMeansFallback);
    TestRunner.run("cmdlineUnchangedByProjection", ProcessNameProjectionTest::cmdlineUnchangedByProjection);
    TestRunner.run("activityThreadChokePointOutOfScope", ProcessNameProjectionTest::activityThreadChokePointOutOfScope);
  }

  private static void resetOverride() {
    Albatross.clearIdentityOverride();
  }

  private static int hookState() {
    try {
      Class<?> processH = Class.forName("qing.albatross.core.Albatross$ProcessH");
      Field f = processH.getDeclaredField("hookState");
      f.setAccessible(true);
      return f.getInt(null);
    } catch (Throwable e) {
      throw new AssertionError("read ProcessH.hookState fail", e);
    }
  }

  private static String overrideFieldValue() {
    try {
      Field f = Albatross.class.getDeclaredField("currentProcessNameOverride");
      f.setAccessible(true);
      return (String) f.get(null);
    } catch (Throwable e) {
      throw new AssertionError("read currentProcessNameOverride fail", e);
    }
  }

  private static void presetOverrideOffFailsOpen() {
    resetOverride();
    String name = Process.myProcessName();
    if (name == null || name.isEmpty())
      throw new AssertionError("host process name must not be null/empty: " + name);
    if (!name.equals(Albatross.currentProcessName()))
      throw new AssertionError("host myProcessName(" + name + ") must equal currentProcessName("
          + Albatross.currentProcessName() + ") in demo process");
    if (overrideFieldValue() != null)
      throw new AssertionError("override must be null before set, got " + overrideFieldValue());
  }

  private static void overrideOnProjectsName() {
    resetOverride();
    String host = Process.myProcessName();
    Albatross.setCurrentProcessNameOverride(GUEST_NAME);
    if (!GUEST_NAME.equals(overrideFieldValue()))
      throw new AssertionError("override field not stored: " + overrideFieldValue());
    // 首次 set 惰性装钩；正常同步完成，这里断言状态机落定
    if (hookState() != 1)
      throw new AssertionError("lazy hook install failed, state=" + hookState());
    long t0 = SystemClock.uptimeMillis();
    String projected = Process.myProcessName();
    if (!GUEST_NAME.equals(projected))
      throw new AssertionError("hooked myProcessName must return projection " + GUEST_NAME + ", got " + projected);
    // 连续读多次：确认 backup 分发稳定、无递归/无抖动
    for (int i = 0; i < 16; i++) {
      if (!GUEST_NAME.equals(Process.myProcessName()))
        throw new AssertionError("projected read #" + i + " unstable");
    }
    Albatross.log("ATAG/identity projected myProcessName=" + projected
        + " host=" + host + " cost_ms=" + (SystemClock.uptimeMillis() - t0));
  }

  private static void overrideClearedFailsOpenWithHookInstalled() {
    // hook 已装（上一用例），clearIdentityOverride 只清字段：必须 fail-open 回原值
    resetOverride();
    String host = Process.myProcessName();
    if (overrideFieldValue() != null)
      throw new AssertionError("clearIdentityOverride must clear process name override");
    if (!host.equals(Process.myProcessName()))
      throw new AssertionError("after clear, myProcessName must fall back to host " + host + ", got "
          + Process.myProcessName());
  }

  private static void overrideEmptyMeansFallback() {
    resetOverride();
    String host = Process.myProcessName();
    Albatross.setCurrentProcessNameOverride("");
    if (overrideFieldValue() != null)
      throw new AssertionError("empty override must normalize to null");
    if (!host.equals(Process.myProcessName()))
      throw new AssertionError("empty override must fall back to host, got " + Process.myProcessName());
    resetOverride();
  }

  /** 红线：投影走 getter hook，绝不调 setArgV0 → /proc/self/cmdline 全程是宿主进程名。 */
  private static void cmdlineUnchangedByProjection() throws Exception {
    resetOverride();
    // 宿主进程名取实际读口（app32/open demo 的 applicationId 不同），不能写死包名
    String host = Process.myProcessName();
    String before = readCmdline();
    Albatross.setCurrentProcessNameOverride(GUEST_NAME);
    String during = readCmdline();
    String viaApi = Process.myProcessName();
    resetOverride();
    String after = readCmdline();
    if (!before.equals(during) || !before.equals(after))
      throw new AssertionError("cmdline changed by projection: before=" + before + " during=" + during
          + " after=" + after);
    if (!host.equals(before))
      throw new AssertionError("cmdline must stay host process name " + host + ", got " + before);
    if (!GUEST_NAME.equals(viaApi))
      throw new AssertionError("projection must still work during this case, got " + viaApi);
  }

  /**
   * 范围断言：本 lane 只盖 myProcessName；Application.getProcessName() 底座
   * （ActivityThread.currentProcessName）不在本投影内，必须仍是宿主名
   * （后续 lane 按  扩展）。
   */
  private static void activityThreadChokePointOutOfScope() {
    resetOverride();
    Albatross.setCurrentProcessNameOverride(GUEST_NAME);
    String appGetProcessName;
    try {
      appGetProcessName = Albatross.currentProcessName();
    } catch (Throwable e) {
      throw new AssertionError("currentProcessName must still work", e);
    } finally {
      resetOverride();
    }
    if (GUEST_NAME.equals(appGetProcessName))
      throw new AssertionError("ActivityThread.currentProcessName must stay host (out of W1-MPN scope), got "
          + appGetProcessName);
  }

  private static String readCmdline() throws Exception {
    File file = new File("/proc/self/cmdline");
    StringBuilder sb = new StringBuilder();
    try (BufferedReader reader = new BufferedReader(new InputStreamReader(new FileInputStream(file)))) {
      int c;
      while ((c = reader.read()) > 0) {
        sb.append((char) c);
      }
    }
    return sb.toString();
  }
}
