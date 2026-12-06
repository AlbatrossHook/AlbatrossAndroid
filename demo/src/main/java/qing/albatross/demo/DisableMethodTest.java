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

import static qing.albatross.demo.AotHookChainTest.isHuaweiDevice;

import android.os.Build;

import qing.albatross.core.Albatross;

public class DisableMethodTest {

  public static int a(int i) {
    return i + 3;
  }

  public String b(int b) {
    return "s" + b;
  }

  public static int a() {
    return 10000;
  }

  public String bb(int b) {
    return "s" + b;
  }


  static void test(boolean hook) throws NoSuchMethodException {
    if (Build.VERSION.SDK_INT == Build.VERSION_CODES.S)
      return;
    assert hook == Albatross.disableMethod(DisableMethodTest.class.getDeclaredMethod("a", int.class));
    assert hook == Albatross.disableMethod(DisableMethodTest.class.getDeclaredMethod("b", int.class));
    assert hook == Albatross.disableMethod(DisableMethodTest.class.getDeclaredMethod("a"), true);
    assert hook == Albatross.disableMethod(DisableMethodTest.class.getDeclaredMethod("bb", int.class), true);
    assert a(123) == 0;
    assert new DisableMethodTest().b(1234) == null;
    if (isHuaweiDevice())
      return;
    try {
      int r = DisableMethodTest.a();
      throw new RuntimeException("exception should be thrown:" + r);
    } catch (Exception ignore) {
    }
    try {
      new DisableMethodTest().bb(123);
      throw new RuntimeException("exception should be thrown");
    } catch (Exception ignore) {
    }
  }


}
