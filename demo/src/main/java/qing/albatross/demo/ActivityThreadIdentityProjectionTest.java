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

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

import qing.albatross.core.Albatross;

/**
 * {@code android.app.ActivityThread} 身份读口投影的设备用例。
 *
 * <p>覆盖 host 单测跑不了的正向腿：真装钩 + override 开/关下，反射读（该 SDK 的
 * 实际读法：{@code getDeclaredMethod("currentProcessName").invoke(null)}）与
 * {@code Application.getProcessName()}、{@code AppGlobals.getInitialApplication()}
 * 都拿到投影值；红线断言：{@code mBoundApplication.processName}/
 * {@code mInitialApplication} 字段零改动，Albatross native 包装层仍返回宿主真值。
 *
 * <p>运行：广播 RUN_TEST（class=ActivityThreadIdentityProjectionTest）。
 * 正向腿要求绑定完成的 app 进程：原生宿主（原生宿主）没有 ActivityThread、
 * system_server 的 ActivityThread 不绑定 mBoundApplication，这类环境整类 SKIP；
 * {@code Application.getProcessName()} 是 API 29+ 读口、{@code Process.myProcessName()}
 * 是 API 33+ 读口，老系统跳过对应子断言。
 * hook 状态/override 字段经反射读（demo 与 core 不同包，测试态成员是包私有）。
 */
public class ActivityThreadIdentityProjectionTest {

  private static final String GUEST_NAME = "qing.albatross.demo.guest";

  /**
   * {@code Application.getProcessName()} 读口：API 29（Android 10）起才是公开静态方法
   * （AOSP 10 的 Application.java 已委托 ActivityThread.currentProcessName）；更老的系统
   * 反射查不到该方法，记为不可用并跳过对应子断言（NoSuchMethodException 不算失败）。
   */
  private static final Method APPLICATION_GET_PROCESS_NAME = resolveApplicationGetProcessName();

  private static Method resolveApplicationGetProcessName() {
    try {
      Method method = android.app.Application.class.getDeclaredMethod("getProcessName");
      method.setAccessible(true);
      return method;
    } catch (NoSuchMethodException e) {
      return null;
    }
  }

  public static void test() throws Throwable {
    resetOverrides();
    // 正向腿必须在 override 前后都能拿到宿主真值，只有绑定完成的 app 进程满足。
    if (currentActivityThread() == null)
      throw new TestRunner.SkipException("无 ActivityThread 实例（原生宿主 原生宿主 不是 app 进程）");
    if (reflectCurrentProcessName() == null || reflectCurrentApplication() == null)
      throw new TestRunner.SkipException("ActivityThread 未绑定 app（宿主进程名/Application 为空，不是 app 进程）");
    TestRunner.run("presetOffFailsOpen", ActivityThreadIdentityProjectionTest::presetOffFailsOpen);
    TestRunner.run("processNameProjectionReflectedRead", ActivityThreadIdentityProjectionTest::processNameProjectionReflectedRead);
    TestRunner.run("processNameMainProcessGateSimulate", ActivityThreadIdentityProjectionTest::processNameMainProcessGateSimulate);
    TestRunner.run("applicationProjectionReflectedRead", ActivityThreadIdentityProjectionTest::applicationProjectionReflectedRead);
    TestRunner.run("guestApplicationBaseContextUsable", ActivityThreadIdentityProjectionTest::guestApplicationBaseContextUsable);
    TestRunner.run("identityClearedFailsOpenWithHookInstalled", ActivityThreadIdentityProjectionTest::identityClearedFailsOpenWithHookInstalled);
    TestRunner.run("frameworkFieldsUnchanged", ActivityThreadIdentityProjectionTest::frameworkFieldsUnchanged);
    TestRunner.run("wrapperSemanticsUnchanged", ActivityThreadIdentityProjectionTest::wrapperSemanticsUnchanged);
  }

  private static void resetOverrides() {
    Albatross.clearIdentityOverride();
  }

  private static int identityHookState() throws Exception {
    Class<?> hookerH = Class.forName("qing.albatross.core.Albatross$ActivityThreadIdentityH");
    Field f = hookerH.getDeclaredField("hookState");
    f.setAccessible(true);
    return f.getInt(null);
  }

  /** 当前进程的 ActivityThread 实例；原生宿主（原生宿主）没有 app 进程，返回 null。 */
  private static Object currentActivityThread() throws Exception {
    Class<?> at = Class.forName("android.app.ActivityThread");
    Method m = at.getDeclaredMethod("currentActivityThread");
    m.setAccessible(true);
    return m.invoke(null);
  }

  /** 反射读 ActivityThread.currentProcessName()（= 该 SDK 的读法）。 */
  private static String reflectCurrentProcessName() throws Exception {
    Class<?> at = Class.forName("android.app.ActivityThread");
    Method m = at.getDeclaredMethod("currentProcessName");
    m.setAccessible(true);
    Object r = m.invoke(null);
    return (String) r;
  }

  /** 反射读 ActivityThread.currentApplication()（= AppGlobals.getInitialApplication 底座）。 */
  private static android.app.Application reflectCurrentApplication() throws Exception {
    Class<?> at = Class.forName("android.app.ActivityThread");
    Method m = at.getDeclaredMethod("currentApplication");
    m.setAccessible(true);
    return (android.app.Application) m.invoke(null);
  }

  /** AppGlobals.getInitialApplication()（SDK 常用的另一读口）。 */
  private static android.app.Application appGlobalsApplication() throws Exception {
    Class<?> ag = Class.forName("android.app.AppGlobals");
    Method m = ag.getDeclaredMethod("getInitialApplication");
    m.setAccessible(true);
    return (android.app.Application) m.invoke(null);
  }

  private static void presetOffFailsOpen() throws Exception {
    resetOverrides();
    String host = Albatross.currentProcessName(); // native 包装层 = 宿主真值
    String reflected = reflectCurrentProcessName();
    if (reflected == null || reflected.isEmpty())
      throw new AssertionError("reflected currentProcessName must not be null/empty, got " + reflected);
    if (!host.equals(reflected))
      throw new AssertionError("fail-open: reflected(" + reflected + ") must equal host(" + host + ")");
    // Application.getProcessName()（API 29+ 读口）必须 fail-open 回宿主名
    if (APPLICATION_GET_PROCESS_NAME != null) {
      String viaApp = (String) APPLICATION_GET_PROCESS_NAME.invoke(null);
      if (!host.equals(viaApp))
        throw new AssertionError("Application.getProcessName fail-open: got " + viaApp);
    }
    android.app.Application app = reflectCurrentApplication();
    if (app == null)
      throw new AssertionError("fail-open: currentApplication must return host app, got null");
    // hook 状态只作日志（同进程先跑过别的测试类时可能已装钩，fail-open 值断言才是本用例主语）
    Albatross.log("ATAG/identity preset state=" + identityHookState()
        + " reflected=" + reflected + " host=" + host);
  }

  private static void processNameProjectionReflectedRead() throws Exception {
    resetOverrides();
    String host = Albatross.currentProcessName();
    Albatross.setCurrentProcessNameOverride(GUEST_NAME);
    if (identityHookState() != 1)
      throw new AssertionError("lazy install failed, state=" + identityHookState());
    // 同款反射读法必须拿到投影值
    String reflected = reflectCurrentProcessName();
    if (!GUEST_NAME.equals(reflected))
      throw new AssertionError("reflected read must return projection " + GUEST_NAME + ", got " + reflected);
    for (int i = 0; i < 16; i++) {
      if (!GUEST_NAME.equals(reflectCurrentProcessName()))
        throw new AssertionError("reflected read #" + i + " unstable");
    }
    // Application.getProcessName()（同底座，API 29+ 读口）同步投影
    String viaApp = null;
    if (APPLICATION_GET_PROCESS_NAME != null) {
      viaApp = (String) APPLICATION_GET_PROCESS_NAME.invoke(null);
      if (!GUEST_NAME.equals(viaApp))
        throw new AssertionError("Application.getProcessName must be projected, got " + viaApp);
    }
    // Albatross native 包装层（init 时备份的原实现）必须仍是宿主真值（容器内部依赖）
    String wrapper = Albatross.currentProcessName();
    if (!host.equals(wrapper))
      throw new AssertionError("Albatross.currentProcessName() wrapper must stay host " + host + ", got " + wrapper);
    // myProcessName 投影不受影响（W1-MPN 共存）；Process.myProcessName 是 API 33+ 读口，
    // 老系统没有该方法，跳过这项共存断言（NoSuchMethodError 不算失败）
    if (android.os.Build.VERSION.SDK_INT >= 33) {
      if (!GUEST_NAME.equals(android.os.Process.myProcessName()))
        throw new AssertionError("myProcessName projection broken by identity hook");
    }
    Albatross.log("ATAG/identity projected reflectedCurrentProcessName=" + reflected
        + " host=" + host + " appGetProcessName=" + viaApp);
  }

  /** 该 SDK 的 isMainProcess 判定复刻：投影后无 ":" 且 == packageName → true。
   *  演示进程的"guest 包名"用 GUEST_NAME 模拟（真实容器里 guest 进程名==guest 包名）。 */
  private static void processNameMainProcessGateSimulate() throws Exception {
    resetOverrides();
    Albatross.setCurrentProcessNameOverride(GUEST_NAME);
    String name = reflectCurrentProcessName();
    boolean isMainProcess = name != null && !name.contains(":") && name.equals(GUEST_NAME);
    resetOverrides();
    String host = reflectCurrentProcessName();
    boolean hostGate = host != null && !host.contains(":") && host.equals(GUEST_NAME);
    if (!isMainProcess)
      throw new AssertionError("projected gate must be main-process=true, name=" + name);
    if (hostGate)
      throw new AssertionError("host gate must be false (host slot name contains ':'): " + host);
  }

  private static void applicationProjectionReflectedRead() throws Exception {
    resetOverrides();
    android.app.Application hostApp = reflectCurrentApplication();
    if (hostApp == null)
      throw new AssertionError("host app must be non-null before override");
    // 真实 Application 实例（new 出来时 mBase=null，正对应 RE 里 guest attach 前的形态）；
    // 投影 API 负责给它补 base Context，使 Context 读口在投影窗口内可用。
    android.app.Application fakeGuest = new android.app.Application();
    Albatross.setCurrentApplicationOverride(fakeGuest);
    if (identityHookState() != 1)
      throw new AssertionError("lazy install failed, state=" + identityHookState());
    android.app.Application viaReflect = reflectCurrentApplication();
    if (viaReflect != fakeGuest)
      throw new AssertionError("reflected currentApplication must return guest instance, got "
          + (viaReflect == null ? "null" : viaReflect.getClass().getName()));
    android.app.Application viaGlobals = appGlobalsApplication();
    if (viaGlobals != fakeGuest)
      throw new AssertionError("AppGlobals.getInitialApplication must return guest instance");
    // wrapper 层语义：override 开 → Albatross.currentApplication() 也返回 guest
    if (Albatross.currentApplication() != fakeGuest)
      throw new AssertionError("Albatross.currentApplication() wrapper must honor override");
    // 投影窗口内 guest 必须"可用"：base Context 由框架补齐，ApplicationInfo 可取
    if (fakeGuest.getBaseContext() == null)
      throw new AssertionError("guest Application must get a base Context in projection window");
    android.content.pm.ApplicationInfo guestInfo = fakeGuest.getApplicationInfo();
    if (guestInfo == null)
      throw new AssertionError("guest.getApplicationInfo() must be non-null in projection window");
    String guestPkg = fakeGuest.getPackageName();
    if (guestPkg == null || guestPkg.isEmpty())
      throw new AssertionError("guest.getPackageName() must not be empty, got " + guestPkg);
    Albatross.log("ATAG/identity guest-base=" + fakeGuest.getBaseContext().getClass().getName()
        + " guestInfo.targetSdk=" + guestInfo.targetSdkVersion + " guestPkg=" + guestPkg);
    resetOverrides();
  }

  /**
   * 投影 API 给"裸" guest Application 补 base Context 的正向腿。
   *
   * <p>为什么必须在框架里修：AOSP 15/16 的文本排版（{@code LineBreakConfig
   * .getResolvedLineBreakStyle}）读 {@code ActivityThread.currentApplication()
   * .getApplicationInfo().targetSdkVersion}。身份投影把 currentApplication() 换成
   * {@code new Application()}（{@code mBase == null}）后，宿主的任何 TextView 排版都会 NPE
   * 打死进程。补 context 必须满足：
   * <ul>
   *   <li>{@code getApplicationInfo()} / {@code getResources()} / {@code getPackageName()} 可用；</li>
   *   <li>投影身份仍是调用方传进来的 guest 引用（引用恒等，不得替换对象）；</li>
   *   <li>同一个 guest 重复投影幂等（base 已补，不抛）。</li>
   * </ul>
   */
  private static void guestApplicationBaseContextUsable() throws Exception {
    resetOverrides();
    android.app.Application hostApp = reflectCurrentApplication();
    if (hostApp == null)
      throw new AssertionError("host app must be non-null before override");
    android.app.Application fakeGuest = new android.app.Application();
    if (fakeGuest.getBaseContext() != null)
      throw new AssertionError("precondition: new Application() must be unattached");
    Albatross.setCurrentApplicationOverride(fakeGuest);
    try {
      if (reflectCurrentApplication() != fakeGuest)
        throw new AssertionError("identity projection must keep the guest instance (reference equality)");
      if (Albatross.currentApplication() != fakeGuest)
        throw new AssertionError("Albatross.currentApplication() wrapper must keep the guest instance");
      if (fakeGuest.getBaseContext() == null)
        throw new AssertionError("framework must attach a base Context to the guest");
      android.content.pm.ApplicationInfo info = fakeGuest.getApplicationInfo();
      if (info == null)
        throw new AssertionError("guest.getApplicationInfo() must be non-null in projection window");
      String pkg = fakeGuest.getPackageName();
      if (pkg == null || pkg.isEmpty())
        throw new AssertionError("guest.getPackageName() must not be empty, got " + pkg);
      if (fakeGuest.getResources() == null)
        throw new AssertionError("guest.getResources() must be non-null in projection window");
      // 同一个 guest 重复投影：幂等（base 还在，不抛 IllegalStateException、不换对象）
      Albatross.setCurrentApplicationOverride(fakeGuest);
      if (reflectCurrentApplication() != fakeGuest || fakeGuest.getBaseContext() == null)
        throw new AssertionError("re-setting the same guest must stay idempotent");
      Albatross.log("ATAG/identity guest-base-context targetSdk=" + info.targetSdkVersion
          + " pkg=" + pkg + " base=" + fakeGuest.getBaseContext().getClass().getName());
    } finally {
      resetOverrides();
    }
  }

  private static void identityClearedFailsOpenWithHookInstalled() throws Exception {
    // hook 已装（上一用例），clear 后必须 fail-open 回宿主真值
    resetOverrides();
    android.app.Application hostApp = reflectCurrentApplication();
    String host = Albatross.currentProcessName();
    if (reflectCurrentApplication() != hostApp)
      throw new AssertionError("after clear, currentApplication must fall back to host app");
    if (!host.equals(reflectCurrentProcessName()))
      throw new AssertionError("after clear, currentProcessName must fall back to host " + host
          + ", got " + reflectCurrentProcessName());
  }

  /** 红线：mBoundApplication.processName / mInitialApplication 字段零改动。 */
  private static void frameworkFieldsUnchanged() throws Exception {
    resetOverrides();
    Class<?> at = Class.forName("android.app.ActivityThread");
    Method cat = at.getDeclaredMethod("currentActivityThread");
    cat.setAccessible(true);
    Object thread = cat.invoke(null);
    Field mf = at.getDeclaredField("mBoundApplication");
    mf.setAccessible(true);
    Object bound = mf.get(thread);
    Class<?> appBindData = Class.forName("android.app.ActivityThread$AppBindData");
    Field processNameField = appBindData.getDeclaredField("processName");
    processNameField.setAccessible(true);
    String before = (String) processNameField.get(bound);
    Field initialAppField = at.getDeclaredField("mInitialApplication");
    initialAppField.setAccessible(true);
    Object initialBefore = initialAppField.get(thread);

    Albatross.setCurrentProcessNameOverride(GUEST_NAME);
    android.app.Application fakeGuest = new android.app.Application();
    Albatross.setCurrentApplicationOverride(fakeGuest);

    String after = (String) processNameField.get(bound);
    Object initialAfter = initialAppField.get(thread);
    resetOverrides();

    if (!java.util.Objects.equals(before, after))
      throw new AssertionError("mBoundApplication.processName changed: before=" + before + " after=" + after);
    if (initialBefore != initialAfter)
      throw new AssertionError("mInitialApplication field was replaced (red line)");
  }

  /** cmdline/AMS 口径零改动的伴随断言（W1-MPN 红线在本 hook 下同样成立）。 */
  private static void wrapperSemanticsUnchanged() throws Exception {
    resetOverrides();
    String before = readCmdline();
    Albatross.setCurrentProcessNameOverride(GUEST_NAME);
    String during = readCmdline();
    resetOverrides();
    String after = readCmdline();
    if (!before.equals(during) || !before.equals(after))
      throw new AssertionError("cmdline changed by identity projection");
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
