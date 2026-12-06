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

import android.annotation.SuppressLint;
import android.app.Application;

import qing.albatross.core.Albatross;
import qing.albatross.demo.android.HandlerHook;

public class App extends Application {

  static boolean isTest;

  static App instance;

  public static boolean test() {
    try {
      if (isTest) {
        DemoMain.testEntry();
        return false;
      }
      isTest = true;
//      testUnix();
      assert Albatross.transactionLevel() == 0;
      Albatross.hookClass(HandlerHook.class);
      DemoMain.testEntry();
      return true;
    } catch (Exception e) {
      throw new RuntimeException(e);
    }
  }

 /* private static void testUnix() {
    String path;
    boolean isAbstract;
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && false) {
      path = instance.getDataDir().getAbsolutePath() + "/albatross_demo";
      isAbstract = false;
    } else {
      path = "albatross_demo";
      isAbstract = true;
    }
    AppRpcHandler appRpcServer = new AppRpcHandler();
    appRpcServer.init(instance.getPackageName());
    UnixRpcServer server = appRpcServer.createServer(path, isAbstract);
    if (server != null) {
      server.setName("Unix server");
      server.start();
      byte[] data = "nihao".getBytes(StandardCharsets.UTF_8);
      server.broadcastMessage((byte) 1, data, data.length);
      byte i = appRpcServer.broadcastTest(1, "2hello", (byte) 3, "4test", 5, (byte) 6, "7arg", 8, 9, (byte) 10, "11demo");
      assert i == 0;
    }
  }*/


  @SuppressLint({"SoonBlockedPrivateApi", "BlockedPrivateApi"})
  @Override
  public void onCreate() {
    instance = this;
//    try {
//      View.class.getDeclaredMethod("getAccessibilityViewId");
//      Class <?> c = Class.forName("android.view.View$ListenerInfo");
//      c.getDeclaredField("mOnScrollChangeListener");
//    } catch (Exception e) {
//      throw new RuntimeException(e);
//    }
    super.onCreate();
  }
}
