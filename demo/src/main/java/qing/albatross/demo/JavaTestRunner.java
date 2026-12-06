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

import android.os.Looper;

import java.util.List;

import qing.albatross.core.Albatross;

/**
 * 原生宿主里的 Java 测试运行器：由 {@code 原生宿主 <apk|dex>}
 * 在"进程内还没有 Java VM"的 原生宿主 里创建 JVM 之后调用（见
 * java 测试宿主）。
 *
 * <p>测试类展开与执行、RUN_TEST 上报行都与 APK 广播路径共用
 * {@link TestSuiteRunner}；区别只在初始化：广播路径由 Activity 调
 * {@code registerAlbatrossLib} + {@code Albatross.init}，这里 native 侧已注册过
 * core 的 native（{@code JVM_FLAG_INIT_AGENT}），本类只需 {@code Albatross.init}。
 *
 * <p>注意：非 Activity 宿主里 {@code Albatross.currentApplication()} 为 null，
 * 依赖 Application/Context 的用例会自行 skip（需要 Context 的用例里有守卫）。
 */
public final class JavaTestRunner {

  /**
   * native 侧调用的入口，参数是 class spec："all" 或逗号分隔的测试类名；
   * args[1] == "--list-only" 时只展开并打印测试类（不执行），供脚本预检/CI 用。
   */
  public static int main(String[] args) {
    String requested = (args != null && args.length > 0 && args[0] != null && !args[0].isEmpty())
        ? args[0] : "all";
    boolean listOnly = args != null && args.length > 1 && "--list-only".equals(args[1]);
    /* 上报行镜像到 stdout：脚本直接抓进程 stdout，不必翻 logcat。 */
    TestRunner.setOutputStream(System.out);
    /* 与 APK 广播路径分流 logcat tag：同设备并发跑 java/APK 套件时，
     * run_apk_tests.sh 按 tag（不看 pid）抓 RUN_TEST 终态，共用 AlbatrossDemo
     * 会让它把本进程的行当成自己 app 的结果（假绿/错误归因）。stdout 镜像
     * 与两个 runner 的解析口径不变。 */
    TestRunner.setLogcatTag("AlbatrossDemoJava");
    /* 供 run_java_tests.sh 的 logcat tag 自检：用本进程 pid 过滤 AlbatrossDemo，
     * 确认 RUN_TEST 行只出现在 AlbatrossDemoJava（防止未来误删 setLogcatTag 后
     * 静默退回假绿）。只走 stdout，不写 logcat。 */
    System.out.println("[java] pid=" + android.os.Process.myPid());
    ClassLoader loader = JavaTestRunner.class.getClassLoader();
    int initFlags = Albatross.FLAG_INJECT | Albatross.FLAG_CALL_CHAIN;
    System.out.println("RUN_TEST start: class=" + requested + ", native=true");
    try {
      /* 原生宿主没有 ActivityThread: 主线程没有 Looper, 建 Handler 的用例会抛
       * "Can't create handler inside thread ... that has not called Looper.prepare()"。
       * 与 app 进程对齐 prepare 一个 main Looper(不 enter 消息循环, 免得用例卡住)。 */
      if (Looper.getMainLooper() == null) {
        Looper.prepareMainLooper();
      }
    } catch (Throwable error) {
      System.out.println("[java] Looper.prepareMainLooper failed: " + error);
    }
    try {
      /* 与 Activity 的 initAlbatross 保持一致: 先加载 demo 的 JNI 库(注册 demo 的
       * native 方法, 如 PropertyTest.getProperty / TestMain.aBackup 等), 再
       * Albatross.init。native 侧已经在创建 JVM 时注册过 core 的 native
       * (JVM_FLAG_INIT_AGENT)，相当于 Activity 里的 registerAlbatrossLib。 */
      System.loadLibrary("api");
    } catch (Throwable error) {
      System.out.println("[java] System.loadLibrary(\"api\") failed: " + error
          + " (依赖它的用例会失败; 确认 --java-lib-path 指向解压出的 demo .so 目录)");
    }
    try {
      if (!Albatross.init(initFlags)) {
        System.out.println("RUN_TEST failed: Albatross.init(" + initFlags + ") -> false");
        return 2;
      }
    } catch (Throwable error) {
      error.printStackTrace(System.out);
      System.out.println("RUN_TEST failed: Albatross.init: " + error);
      return 2;
    }
    List<String> classNames;
    try {
      classNames = TestSuiteRunner.expandTestClasses(requested, loader);
    } catch (Throwable error) {
      System.out.println("RUN_TEST failed: expand classes: " + error);
      return 2;
    }
    StringBuilder joined = new StringBuilder();
    for (String className : classNames) {
      if (joined.length() > 0) {
        joined.append(',');
      }
      joined.append(className);
    }
    TestRunner.report("RUN_TEST list: " + joined);
    if (listOnly) {
      return 0;
    }
    TestSuiteRunner.Summary summary;
    try {
      summary = TestSuiteRunner.runAll(classNames, loader);
    } catch (Throwable error) {
      error.printStackTrace(System.out);
      return 2;
    }
    return summary.hasFailure() ? 1 : 0;
  }

  private JavaTestRunner() {
  }
}
