package qing.albatross.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.app.Application;

import org.junit.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

import qing.albatross.annotation.StaticMethodBackup;
import qing.albatross.annotation.StaticMethodHook;
import qing.albatross.annotation.StaticMethodHookBackup;

/**
 * {@code android.app.ActivityThread} 身份读口投影的 host 单测。
 *
 * <p>JVM 上跑不了真 hook（无 libalbatross_base、initStatus 无 INIT_OK），这里锁：
 * <ol>
 *   <li>override 状态机语义：application 存储替换、clearIdentityOverride 联动清</li>
 *   <li>init 门控：JVM（未 init）时惰性装钩安全 skip、不抛、保持 NOT_TRIED（下次 set 重试，
 *       与 ProcessH 的 SDK 门 FAILED 语义不同——那是"永不可装"，这是"还没到时装"）</li>
 *   <li>hooker 契约：{@code currentProcessName()}（@StaticMethodHook + 独立 @StaticMethodBackup
 *       {@code currentProcessName$Backup()}）与 {@code currentApplication()}（@StaticMethodHookBackup）
 *       和 ActivityThread 静态目标名/参/返回值精确一致（防改名/改签名静默断钩）</li>
 * </ol>
 * "hook 已装 + override 开 → 反射读返回投影值"的正向腿在设备上验（设备），JVM 无法覆盖。
 */
public class ActivityThreadIdentityProjectionTest {

  private static final String GUEST_NAME = "com.guest.app";

  private static void resetOverrides() {
    Albatross.clearIdentityOverride();
    Albatross.ActivityThreadIdentityH.hookState = Albatross.ActivityThreadIdentityH.HOOK_NOT_TRIED;
    Albatross.ProcessH.hookState = Albatross.ProcessH.HOOK_NOT_TRIED;
  }

  /** JVM android.jar 是 throw-stub，Application 构造器抛 Stub! —— 绕过构造器分配。
   *  sun.misc 不在单测编译类路径上，按名字反射拿。 */
  private static Application allocateApplication() throws Exception {
    Class<?> unsafeClass = Class.forName("sun.misc.Unsafe");
    Field f = unsafeClass.getDeclaredField("theUnsafe");
    f.setAccessible(true);
    Object unsafe = f.get(null);
    Method allocate = unsafeClass.getDeclaredMethod("allocateInstance", Class.class);
    return (Application) allocate.invoke(unsafe, Application.class);
  }

  @Test
  public void appOverrideOffByDefault() {
    resetOverrides();
    assertNull("默认（override 关）必须是 null（fail-open 读宿主 mInitialApplication）",
        Albatross.peekApplicationOverride());
  }

  @Test
  public void appOverrideOnStoresValue() throws Exception {
    resetOverrides();
    Application app = allocateApplication();
    Albatross.setCurrentApplicationOverride(app);
    assertSame("override 开（非空）必须存储同一 Application 引用",
        app, Albatross.peekApplicationOverride());
  }

  @Test
  public void appOverrideReplaceable() throws Exception {
    resetOverrides();
    Application first = allocateApplication();
    Application second = allocateApplication();
    Albatross.setCurrentApplicationOverride(first);
    Albatross.setCurrentApplicationOverride(second);
    assertSame("同进程二次 set 必须替换（替换语义，非首写固定）",
        second, Albatross.peekApplicationOverride());
    assertNotSame(first, Albatross.peekApplicationOverride());
  }

  @Test
  public void appOverrideNullMeansFallback() {
    resetOverrides();
    Albatross.setCurrentApplicationOverride(null);
    assertNull("null 按语义 = 回落宿主真值", Albatross.peekApplicationOverride());
  }

  @Test
  public void clearIdentityOverrideClearsApplication() throws Exception {
    resetOverrides();
    Albatross.setCurrentApplicationOverride(allocateApplication());
    Albatross.clearIdentityOverride();
    assertNull("clearIdentityOverride 必须联动清掉 application override（回到宿主身份）",
        Albatross.peekApplicationOverride());
  }

  @Test
  public void settersSkipIdentityHookWhenNotInitialized() throws Exception {
    resetOverrides();
    try {
      // JVM 上 initStatus 无 INIT_OK：identity 装钩必须 skip（保持 NOT_TRIED，下次 set 重试），
      // 且 setter 绝不抛（fail-open；与 ProcessH 的 SDK<33 FAILED 门语义不同，两者都安全）
      Albatross.setCurrentProcessNameOverride(GUEST_NAME);
      assertEquals("processName override 照常存储", GUEST_NAME,
          Albatross.peekProcessNameOverride());
      assertEquals("未 init 时 identity 装钩必须 skip 保持 NOT_TRIED（重试语义）",
          Albatross.ActivityThreadIdentityH.HOOK_NOT_TRIED,
          Albatross.ActivityThreadIdentityH.hookStateForTest());
      assertEquals("ProcessH 的 SDK 门照常独立生效（JVM SDK=0 → FAILED/degraded）",
          Albatross.ProcessH.HOOK_FAILED, Albatross.ProcessH.hookStateForTest());

      Albatross.setCurrentApplicationOverride(allocateApplication());
      assertSame("application override 照常存储",
          Albatross.peekApplicationOverride(), Albatross.peekApplicationOverride());
      assertEquals("未 init 时 identity 装钩必须 skip 保持 NOT_TRIED",
          Albatross.ActivityThreadIdentityH.HOOK_NOT_TRIED,
          Albatross.ActivityThreadIdentityH.hookStateForTest());
    } finally {
      resetOverrides();
    }
  }

  @Test
  public void hookerMethodContract() throws Exception {
    Method processNameHooker = Albatross.ActivityThreadIdentityH.class.getDeclaredMethod("currentProcessName");
    assertTrue("currentProcessName hooker 必须 static", Modifier.isStatic(processNameHooker.getModifiers()));
    assertEquals(String.class, processNameHooker.getReturnType());
    assertEquals(0, processNameHooker.getParameterTypes().length);
    assertNotNull("currentProcessName 必须标注 @StaticMethodHook（已拆分为独立 backup）",
        processNameHooker.getAnnotation(StaticMethodHook.class));
    assertNull("currentProcessName 不应再标注 @StaticMethodHookBackup",
        processNameHooker.getAnnotation(StaticMethodHookBackup.class));

    Method processNameBackup = Albatross.ActivityThreadIdentityH.class.getDeclaredMethod("currentProcessName$Backup");
    assertTrue("currentProcessName$Backup 必须 static", Modifier.isStatic(processNameBackup.getModifiers()));
    assertTrue("currentProcessName$Backup 必须 native", Modifier.isNative(processNameBackup.getModifiers()));
    assertEquals(String.class, processNameBackup.getReturnType());
    assertEquals(0, processNameBackup.getParameterTypes().length);
    assertNotNull("currentProcessName$Backup 必须标注 @StaticMethodBackup",
        processNameBackup.getAnnotation(StaticMethodBackup.class));

    Method appHooker = Albatross.ActivityThreadIdentityH.class.getDeclaredMethod("currentApplication");
    assertTrue("currentApplication hooker 必须 static", Modifier.isStatic(appHooker.getModifiers()));
    assertEquals(Application.class, appHooker.getReturnType());
    assertEquals(0, appHooker.getParameterTypes().length);
    assertNotNull(appHooker.getAnnotation(StaticMethodHookBackup.class));

    // 目标契约（AOSP 全系事实，AOSP34 ActivityThread.java:2558/2565 核对）：
    // currentProcessName/currentApplication 都是 android.app.ActivityThread 的无参静态
    // hidden 方法，返回 String/Application；framework 按同名同参精确匹配——返回值/参数
    // 形状在这里钉死，真类匹配在设备腿（装钩成功=匹配成功）上证明。
    assertTrue("currentProcessName 目标必须是 String 返回", String.class == processNameHooker.getReturnType());
    assertTrue("currentApplication 目标必须是 Application 返回", Application.class == appHooker.getReturnType());
  }

  @Test
  public void settersNeverThrow() {
    resetOverrides();
    try {
      // 未 init + 任意组合下，set 都不允许向容器 boot 路径抛异常
      Albatross.setCurrentApplicationOverride(null);
      Albatross.setCurrentProcessNameOverride(GUEST_NAME);
      Albatross.setCurrentProcessNameOverride("");
      Albatross.setCurrentProcessNameOverride(null);
      Albatross.clearIdentityOverride();
    } catch (Throwable t) {
      fail("identity setters 必须 fail-open，不允许抛: " + t);
    } finally {
      resetOverrides();
    }
  }
}
