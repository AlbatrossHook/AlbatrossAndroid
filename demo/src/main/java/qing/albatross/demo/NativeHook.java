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

import android.accounts.Account;
import android.bluetooth.BluetoothDevice;

import qing.albatross.annotation.MethodBackup;
import qing.albatross.annotation.MethodHook;
import qing.albatross.annotation.StaticMethodHookBackup;
import qing.albatross.annotation.TargetClass;
import qing.albatross.core.Albatross;
import qing.albatross.exception.AlbatrossErr;

public class NativeHook {

  @TargetClass(className = "dalvik.system.VMRuntime")
  static class VMRuntimeH {
    @StaticMethodHookBackup
    static void setProcessDataDirectory(String dataDir) {
      Albatross.log("setProcessDataDirectory：" + dataDir);
      setProcessDataDirectory(dataDir);
    }
  }

  static class BluetoothHook {
    @MethodBackup
    static native String getAddress(BluetoothDevice device);


    @MethodHook
    static String getAddress$Hook(BluetoothDevice device) {
      String address = getAddress(device);
      Albatross.log("getAddress:" + address);
      return address;
    }
  }

  @TargetClass(Account.class)
  static class AccountH {

    @MethodBackup
    private native String getAccessId();

  }

  public static void test(boolean hook) throws AlbatrossErr {
    if (hook) {
      Albatross.hookClass(AccountH.class);
      Albatross.hookClass(BluetoothHook.class);
      Albatross.hookClass(VMRuntimeH.class);
    }
  }
}
