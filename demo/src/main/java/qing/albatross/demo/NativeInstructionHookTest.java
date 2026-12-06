package qing.albatross.demo;

import static qing.albatross.demo.TestMain.testGc;

import qing.albatross.nativehook.AlbNative;
import qing.albatross.nativehook.HookRecord;

public class NativeInstructionHookTest {

  static native int getInt(int i1, byte b2, long l3);

  static native int getIntNativeThread(int i1, byte b2, long l3);

  static native String getString(String a);

  static int count = 0;

  public static void test() {
    int v = getInt(1, (byte) 2, 3);
    assert v == 12 : v;
    v = getIntNativeThread(2, (byte) 3, 3);
    assert v == 23 : v;
    HookRecord hookRecord = AlbNative.hookInstruction("api", "Java_qing_albatross_demo_NativeInstructionHookTest_getInt", (invokeContext, userdata) -> {
      boolean javaThread = invokeContext.isJavaThread();
      long a2 = invokeContext.getNthArgument(2);
      long a3 = invokeContext.getNthArgument(3);
      // 钩子窗口内(读参数之前)触发 GC: 每 64 次调用一次, 全程 ~1.5k 次调用 = ~25 次 GC,
      // Java 线程与 native 线程两条路径都覆盖到。**不要写成 `(count & 64) == 0`** ——
      // 那是按位判断, 一半的调用都会触发完整 GC(testGc 含 10 万对象分配 + 全量 GC),
      // 单类耗时 221s 起步(实测 770 次 GC, 其中一次后台 GC 停顿 61s)。
      // 单类耗时因此可以到几百秒（实测 221s），别把它当挂起。
      if ((count % 64) == 0) {
        testGc();
      }
      count++;
      if (javaThread) {
        assert a2 == 1 : a2;
        assert a3 == 2 : a3;
        Class<?> clz = invokeContext.getNthArgument(1, Class.class);
        assert clz == NativeInstructionHookTest.class;
        invokeContext.setNthArgument(2, 4);
        invokeContext.setNthArgument(3, 5);
      } else {
        assert a2 == 6 : a2;
        assert a3 == 7 : a3;
        Class<?> clz = invokeContext.getNthArgument(1, Class.class);
        assert clz == null;
        invokeContext.setNthArgument(2, 8);
        invokeContext.setNthArgument(3, 9);
      }
    }, ((invokeContext, userdata) -> {
      boolean javaThread = invokeContext.isJavaThread();
      long result = invokeContext.getResult();
      if (javaThread) {
        assert result == 45 : result;
        invokeContext.setResult(1222);
      } else {
        assert result == 89 : result;
        invokeContext.setResult(2048);
      }
    }), 1);
    callHookMethod(hookRecord, 1);

    Thread thread = new Thread() {
      @Override
      public void run() {
        callHookMethod(hookRecord, 512);
      }
    };
    thread.start();
    callHookMethod(hookRecord, 256);
    try {
      thread.join();
    } catch (InterruptedException e) {
      throw new RuntimeException(e);
    }
    assert hookRecord.unHook();
    v = getInt(1, (byte) 2, 3);
    assert v == 12 : v;
    assert !hookRecord.unHook();
    v = getInt(2, (byte) 3, 3);
    assert v == 23 : v;
    testRegister();
  }

  // JNI 静态函数 getInt(JNIEnv*, jclass, i1, b2, l3) 中 i1 所在的参数寄存器；
  // x86 参数全部在栈上，返回 null 表示无参数寄存器
  private static String firstIntArgRegister() {
    String arch = System.getProperty("os.arch", "");
    // armv8l 是 64 位硬件跑 32 位系统, 仍是 32 位寄存器
    if (arch.contains("aarch64") || (arch.contains("armv8") && !arch.endsWith("l"))) {
      return "x2";
    }
    if (arch.startsWith("arm")) {
      return "r2";
    }
    if (arch.contains("x86_64")) {
      return "edx";
    }
    return null;
  }

  private static boolean isArmArch() {
    String arch = System.getProperty("os.arch", "");
    return arch.contains("arm") || arch.contains("aarch64");
  }

  private static void testRegister() {
    final String argReg = firstIntArgRegister();
    final boolean[] invalidRejected = {false};
    HookRecord hookRecord = AlbNative.hookInstruction("api",
        "Java_qing_albatross_demo_NativeInstructionHookTest_getInt", (invokeContext, userdata) -> {
          if (argReg != null) {
            long vInReg = invokeContext.getRegister(argReg);
            assert vInReg == 7 : vInReg;
            assert vInReg == invokeContext.getNthArgument(2);
          }
          assert invokeContext.getPC() != 0;
          assert invokeContext.getSP() != 0;
          assert invokeContext.getFP() != 0;
          if (isArmArch()) {
            assert invokeContext.getLR() != 0;
          }
          try {
            invokeContext.getRegister("qq9");
          } catch (IllegalArgumentException e) {
            invalidRejected[0] = true;
          }
          if (argReg != null) {
            invokeContext.setRegister(argReg, 12);
          }
        }, null, 2);
    int v = getInt(7, (byte) 8, 9);
    // 寄存器写生效时 i1 被改为 12：12*10+8=128；x86 上寄存器不可写参数：7*10+8=78
    assert v == (argReg != null ? 128 : 78) : v;
    assert invalidRejected[0];
    assert hookRecord.unHook();
    v = getInt(7, (byte) 8, 9);
    assert v == 78 : v;
  }

  private static void callHookMethod(HookRecord hookRecord, int tryTime) {
    int v;
    for (int i = 0; i < tryTime; i++) {
      assert hookRecord != null;
      v = getInt(1, (byte) 2, 3);
      assert v == 1222 : v;
      v = getIntNativeThread(6, (byte) 7, 3);
      assert v == 2048 : v;
      /* 心跳：这一轮在两个线程上共 768 次 JNI 调用，32 位 app32 上单轮就能超过运行器的
       * 90s"无进展"窗口（曾被误判成 TIMEOUT，复跑又过）。每 64 轮打一行 RUN_TEST case:
       * progress，让运行器知道还在推进；见 TestRunner.progress。 */
      if ((i & 63) == 63)
        TestRunner.progress("iter " + (i + 1) + "/" + tryTime);
    }
  }
}
