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


/**
 * 内置默认 native trace 的触发靶子(run_native_trace_smoke.py 用):
 * 反复调用 demo 的 native 函数, 让外部通过 AppApi.traceNativeFunction 追踪的
 * 窗口里有确定的调用流; 本身不做任何 hook, 也不做断言。
 */
public class NativeTraceTriggerTest {

  static native long targetAddress();

  /** 访存靶子(读写全局缓冲)的运行时地址: 默认 trace 的 mem 行要它有显式访存 */
  static native long traceMemTarget();

  /** 调用访存靶子(本体 traceMemTarget 指向的 C 函数) */
  static native int traceMemTouch(int seed);

  public static void test() {
    // 直写 logcat: 注入后 Albatross.log 会被框架 logger 重定向, 冒烟读不到
    android.util.Log.i("NativeTraceTrigger", "NATIVE_TRACE_TARGET=" + Long.toHexString(traceMemTarget()));
    android.util.Log.i("NativeTraceTrigger",
        "NATIVE_TRACE_TARGET_GETINT=" + Long.toHexString(targetAddress()));
    for (int i = 0; i < 500; i++) {
      traceMemTouch(1000 + i);
      NativeHookTest.getInt(1000 + i);
    }
  }
}
