package qing.albatross.demo;

import android.app.Application;

import qing.albatross.common.AppMetaInfo;
import qing.albatross.core.Albatross;

/**
 * guest 身份 override 回归（host-mode / 免 root 多开容器的框架侧基础能力）。
 *
 * <p>本仓库只包含 core/server/ocean/annotation，`AppHostAgent`（agent_lib_common）在
 * AlbatrossServer 的 albatross-java 工程里，所以这里覆盖 core 层的身份 API：
 * {@link Albatross#setCurrentApplicationOverride}/{@code setCurrentPackageNameOverride}/
 * {@code clearIdentityOverride} 与 {@link AppMetaInfo#setGuest}/{@code clearGuest}。
 * 完整的 host-mode 插件驱动用例见内部仓 demo 的 HostModeTest。
 */
public class IdentityOverrideTest {

  private static void check(boolean condition, String message) {
    if (!condition)
      throw new AssertionError(message);
  }

  public static void test() {
    Application hostApp = Albatross.currentApplication();
    String hostPkg = Albatross.currentPackageName();

    TestRunner.run("applicationOverride", () -> {
      Application fake = new Application();
      try {
        check(hostApp == null || Albatross.currentApplication() == hostApp,
            "precondition: currentApplication is not host app");
        Albatross.setCurrentApplicationOverride(fake);
        check(Albatross.currentApplication() == fake, "currentApplication override not active");
        Albatross.setCurrentApplicationOverride(null);
        check(Albatross.currentApplication() == hostApp,
            "currentApplication did not fall back to host");
      } finally {
        Albatross.setCurrentApplicationOverride(null);
      }
    });

    TestRunner.run("packageNameOverride", () -> {
      try {
        Albatross.setCurrentPackageNameOverride("com.example.guest");
        check("com.example.guest".equals(Albatross.currentPackageName()),
            "currentPackageName override not active");
      } finally {
        Albatross.setCurrentPackageNameOverride(null);
      }
      String now = Albatross.currentPackageName();
      check(hostPkg == null ? now == null : hostPkg.equals(now),
          "currentPackageName did not fall back to host: " + now);
    });

    TestRunner.run("clearIdentity", () -> {
      Application fake = new Application();
      try {
        Albatross.setCurrentApplicationOverride(fake);
        Albatross.setCurrentPackageNameOverride("com.example.guest2");
        Albatross.clearIdentityOverride();
        check(Albatross.currentApplication() == hostApp, "clearIdentity app");
        String now = Albatross.currentPackageName();
        check(hostPkg == null ? now == null : hostPkg.equals(now),
            "clearIdentity package: " + now);
      } finally {
        Albatross.clearIdentityOverride();
      }
    });

    TestRunner.run("guestMeta", () -> {
      try {
        AppMetaInfo.setGuest("com.example.meta", 0x1_0000_0001L, "sig");
        check("com.example.meta".equals(AppMetaInfo.packageName), "setGuest packageName");
        check(AppMetaInfo.versionCodeLong == 0x1_0000_0001L,
            "setGuest versionCodeLong=" + AppMetaInfo.versionCodeLong);
        check(AppMetaInfo.versionCode == (int) 0x1_0000_0001L,
            "setGuest versionCode=" + AppMetaInfo.versionCode);
        check("sig".equals(AppMetaInfo.signature), "setGuest signature");
      } finally {
        AppMetaInfo.clearGuest();
      }
      check(AppMetaInfo.packageName == null, "clearGuest packageName");
      check(AppMetaInfo.versionCodeLong == 0, "clearGuest versionCodeLong");
    });

    TestRunner.run("cleanup", () -> {
      Albatross.clearIdentityOverride();
      AppMetaInfo.clearGuest();
      check(Albatross.currentApplication() == hostApp, "cleanup currentApplication");
    });
  }
}
