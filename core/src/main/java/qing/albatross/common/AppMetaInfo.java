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
package qing.albatross.common;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;

public class AppMetaInfo {
  public static String packageName;
  public static int versionCode;
  /**
   * 完整版本号（API 28+ 的 longVersionCode 可能超出 int）；{@link #versionCode} 保留给
   * 既有的 hooker 注解比较（minAppVersion/maxAppVersion 是 int），不要改它的类型。
   */
  public static long versionCodeLong;
  public static String signature;

  public static void fetchFromContext(Context app) {
    String packageName = app.getPackageName();
    AppMetaInfo.packageName = packageName;
    try {
      PackageInfo packageInfo;
      packageInfo = app.getPackageManager().getPackageInfo(packageName, 0);
      AppMetaInfo.versionCode = packageInfo.versionCode;
      // getLongVersionCode 是 API 28+；低版本用 int 版本号（minSdk 26）
      AppMetaInfo.versionCodeLong = Build.VERSION.SDK_INT >= 28
          ? packageInfo.getLongVersionCode() : packageInfo.versionCode;
    } catch (PackageManager.NameNotFoundException ignore) {
    }
  }

  /**
   * host-mode（宿主 App 进程里跑 guest App）下把"身份"设成 guest：
   * hooker 注解的版本判断、插件里读 {@code AppMetaInfo.packageName/signature} 的地方
   * 都会看到 guest，而不是宿主。日志目录不跟着这里走——用
   * {@code PluginMessage.setLogger(hostLogDir, ...)} 显式指定。
   */
  public static void setGuest(String packageName, long versionCode, String signature) {
    AppMetaInfo.packageName = packageName;
    AppMetaInfo.versionCode = (int) versionCode;
    AppMetaInfo.versionCodeLong = versionCode;
    AppMetaInfo.signature = signature;
  }

  /** 清掉 guest 身份（可选；host-mode 退出或需要回到宿主身份时用）。 */
  public static void clearGuest() {
    AppMetaInfo.packageName = null;
    AppMetaInfo.versionCode = 0;
    AppMetaInfo.versionCodeLong = 0;
    AppMetaInfo.signature = null;
  }
}
