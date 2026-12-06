package qing.albatross.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.os.Process;

import org.junit.Test;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

import qing.albatross.annotation.StaticMethodHookBackup;

/**
 * {@code Process.myProcessName()} per-instance 投影的 host 单测。
 *
 * <p>JVM 上跑不了真 hook（无 libalbatross_base、SDK_INT=0），这里锁三件事：
 * <ol>
 *   <li>override 状态机语义：null/空回落、非空存储、替换、clearIdentityOverride 联动清</li>
 *   <li>API 门控：SDK&lt;33（JVM 的 SDK_INT=0）时惰性装钩安全 skip、不抛、标 FAILED</li>
 *   <li>hooker 契约：@StaticMethodHookBackup(minSdk=33) 在位、方法名/签名与
 *       android.os.Process.myProcessName 精确一致（防改名/改签名静默断钩）</li>
 * </ol>
 * "hook 已装 + override 开 → 返回投影值" 的正向腿在设备上验（设备），JVM 无法覆盖。
 */
public class ProcessNameProjectionTest {

  private static void resetOverride() {
    Albatross.setCurrentProcessNameOverride(null);
  }

  private static int sdkInt() {
    return android.os.Build.VERSION.SDK_INT; // JVM: android.jar stub -> 0
  }

  @Test
  public void overrideOffByDefault() {
    resetOverride();
    assertNull("默认（override 关）必须是 null（fail-open 读宿主真值）",
        Albatross.peekProcessNameOverride());
  }

  @Test
  public void overrideOnStoresValue() {
    resetOverride();
    Albatross.setCurrentProcessNameOverride("com.guest.app");
    assertEquals("override 开（非空）必须存储投影值",
        "com.guest.app", Albatross.peekProcessNameOverride());
  }

  @Test
  public void overrideReplaceable() {
    resetOverride();
    Albatross.setCurrentProcessNameOverride("com.guest.app");
    Albatross.setCurrentProcessNameOverride("com.guest.app:remote");
    assertEquals("同进程二次 set 必须替换（main/remote 两槽各自 boot 一次）",
        "com.guest.app:remote", Albatross.peekProcessNameOverride());
  }

  @Test
  public void overrideEmptyOrNullMeansFallback() {
    resetOverride();
    Albatross.setCurrentProcessNameOverride("");
    assertNull("空串按 spec 语义 = 回落宿主真值（归一为 null）",
        Albatross.peekProcessNameOverride());
    Albatross.setCurrentProcessNameOverride(null);
    assertNull(Albatross.peekProcessNameOverride());
  }

  @Test
  public void clearIdentityOverrideClearsProcessName() {
    resetOverride();
    Albatross.setCurrentProcessNameOverride("com.guest.app");
    Albatross.clearIdentityOverride();
    assertNull("clearIdentityOverride 必须联动清掉进程名投影（回到宿主身份）",
        Albatross.peekProcessNameOverride());
  }

  @Test
  public void apiGateSkipsHookBelow33() {
    resetOverride();
    Albatross.ProcessH.hookState = Albatross.ProcessH.HOOK_NOT_TRIED;
    try {
      // JVM 上 SDK_INT=0（android.jar stub），走 SDK<33 门控：
      // 必须 skip + 标 FAILED，且绝不抛（setter 对调用方永远安全）
      Albatross.setCurrentProcessNameOverride("com.guest.app");
      assertEquals("投影值照常存储（装钩与否不影响 override 状态）",
          "com.guest.app", Albatross.peekProcessNameOverride());
      assertEquals("SDK<33 时装钩必须被门控跳过并标 FAILED（degraded）",
          Albatross.ProcessH.HOOK_FAILED, Albatross.ProcessH.hookStateForTest());
    } finally {
      resetOverride();
      Albatross.ProcessH.hookState = Albatross.ProcessH.HOOK_NOT_TRIED;
    }
  }

  @Test
  public void hookerMethodContract() throws Exception {
    Method hooker = Albatross.ProcessH.class.getDeclaredMethod("myProcessName");
    assertTrue("hooker 必须是 static", Modifier.isStatic(hooker.getModifiers()));
    assertEquals(String.class, hooker.getReturnType());
    assertEquals(0, hooker.getParameterTypes().length);

    StaticMethodHookBackup anno = hooker.getAnnotation(StaticMethodHookBackup.class);
    assertNotNull("@StaticMethodHookBackup 必须在位（同名自调用 = backup 语义依赖它）", anno);
    assertEquals("minSdk 必须是 33（myProcessName API 33 新增，低版本安全 skip）",
        33, anno.minSdk());

    Method target = Process.class.getDeclaredMethod("myProcessName");
    assertTrue("目标 android.os.Process.myProcessName 是 static", Modifier.isStatic(target.getModifiers()));
    assertEquals("hooker 与目标签名必须精确一致（框架按同名同参精确匹配）",
        target.getParameterTypes().length, hooker.getParameterTypes().length);
    assertEquals(target.getReturnType(), hooker.getReturnType());
  }

  @Test
  public void setterNeverThrows() {
    resetOverride();
    try {
      // 未 init + SDK 门的任意组合下，set 都不允许向容器 boot 路径抛异常
      Albatross.setCurrentProcessNameOverride("com.guest.app");
      Albatross.setCurrentProcessNameOverride("");
      Albatross.setCurrentProcessNameOverride(null);
    } catch (Throwable t) {
      fail("setCurrentProcessNameOverride 必须 fail-open，不允许抛: " + t);
    } finally {
      resetOverride();
    }
  }
}
