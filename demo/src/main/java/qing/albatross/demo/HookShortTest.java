package qing.albatross.demo;

import java.lang.reflect.Method;
import java.util.ArrayList;

import qing.albatross.annotation.MethodBackup;
import qing.albatross.annotation.MethodHook;
import qing.albatross.annotation.MethodHookBackup;
import qing.albatross.annotation.StaticMethodHookBackup;

import qing.albatross.core.Albatross;
import qing.albatross.exception.AlbatrossErr;

public class HookShortTest {

  /**
   * 内部版这里用 agent 模块的 ThreadDumper.dumpAllThreadsIncludingNative():
   * 既是失败时的线程现场, 也顺带把短方法撑出足够的方法体.
   * 开源版没有 agent 模块, 用等价工作量的本地垫片保持方法体长度语义.
   */
  private static void dumpAllThreads() {
    Thread.getAllStackTraces();
  }


  static class A {


    native void n(String a);

    static Boolean value;


    static int a() {
      dumpAllThreads();
      if (value)
        return 2;
      return 1;
    }

    boolean c() {
      dumpAllThreads();
      return value;
    }

    static void dumpThread() {
      dumpAllThreads();
    }

    static int a2() {
      dumpThread();
      return 2;
    }

    int c2() {
      dumpThread();
      return 1;
    }


  }

  static class AHook {

    /* native 目标走 JNI 函数级 hook（albatross 框架 doc/framework_feedback/
       bug-hookshorttest 增补 15~20）：hook 必须显式调用 @MethodBackup native 方法拿原
       实现（不再用"自调用=backup"的 @MethodHookBackup 形态——JNI 派发只有
       CallStatic*MethodA 一条安全通道，live entry 必须留给 hook 体）。 */
    @MethodHook
    static private void n$Hook(Object thiz, String v) {
      Albatross.log("enter native n:" + v);
      A.value = true;
      n(thiz, "change:" + v);
      A.value = null;
      Albatross.log("leave native n:" + v);
    }

    @MethodBackup
    static private native void n(Object thiz, String v);

    @StaticMethodHookBackup
    static int a() {
      dumpAllThreads();
      return a() + 1;
    }

    @MethodBackup
    private native boolean c();

    @MethodHook
    private boolean c$Hook() {
      dumpAllThreads();
      return c();
    }

    @StaticMethodHookBackup
    static int a2() {
      dumpAllThreads();
      return a2() + 1;
    }

    @MethodBackup
    private native int c2();

    @MethodHook
    private int c2$Hook() {
      dumpAllThreads();
      return c2() + 1;
    }
  }

  static class AHook2 {
    @StaticMethodHookBackup
    static int a() {
      return a() + 1;
    }

    @MethodBackup
    private native boolean c();

    @MethodHook
    private boolean c$Hook() {
      dumpAllThreads();
      return c();
    }
  }

  static void test() throws AlbatrossErr, NoSuchMethodException {
    if (Albatross.isMainThread()) {
      Albatross.log("run in other thread");
      final Throwable[] failure = new Throwable[1];
      Thread worker = new Thread() {
        @Override
        public void run() {
          try {
            test();
          } catch (Throwable e) {
            failure[0] = e;
            throw new RuntimeException(e);
          }
        }
      };
      worker.start();
      /*
       * 原生宿主(原生宿主)里运行器的测试线程就是主线程, 但这里没有 UI:
       * 必须等它跑完再返回。不等的话类级判定会立刻报 PASS, 后台线程里的断言失败被
       * 吞掉; 而且它的 hookClass/unhookClass(以及末尾的 unhook)会与后续用例并发,
       * 两个 hook 安装事务互相干扰 —— 实测顺序跑 HookShortTest,HookTriggerTest 时
       * HookTriggerTest 的 m1 hook "装上了但调用不生效"(assert A.m1()==2 失败)。
       * app 进程保留"后台线程跑、主线程不阻塞"的语义(脚本链路全部走
       * background=true, 不经过这里; 手工 UI 跑不能把主线程卡 50 秒)。
       * 坑
       */
      if (Albatross.currentApplication() == null) {
        try {
          worker.join();
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
        }
        Throwable t = failure[0];
        if (t instanceof AlbatrossErr)
          throw (AlbatrossErr) t;
        if (t instanceof NoSuchMethodException)
          throw (NoSuchMethodException) t;
        if (t != null)
          throw new RuntimeException(t);
      }
      return;
    }
//    assert A.a() == 1;
//    assert !(new A()).c();
    boolean compileMethodTest = false;
    int r = Albatross.hookClass(AHook.class, A.class);
    assert r >= 2;
    (new A()).n("test");
    Method dumpThread = A.class.getDeclaredMethod("dumpThread");
    Thread t = new Thread("short gc test") {
      @Override
      public void run() {
        for (int j = 0; j < 520; j++) {
          for (int i = 0; i < 256; i++) {
            ArrayList<String> s = new ArrayList<>();
            s.add(i + "demo");
          }
          if (compileMethodTest) {
            boolean r = Albatross.compileMethod(dumpThread);
            if (!r) {
              Albatross.log("compile method fail");
            }
          }

          System.gc();
          try {
            Thread.sleep(100);
          } catch (InterruptedException e) {
          }
          if (compileMethodTest)
            Albatross.decompileMethod(dumpThread, false);
          if ((j & 7) == 0) {
            Albatross.log("gc:" + j);
          }
        }
        Albatross.log("finish gc test");
      }
    };
    t.start();

    for (int i = 0; i < 520; i++) {
      assert A.a2() == 3;
      assert (new A()).c2() == 2;
      try {
        Thread.sleep(100);
      } catch (InterruptedException e) {
      }
      if ((i & 7) == 0) {
        (new A()).n("i-" + i);
        Albatross.log("sleep:" + i);
      }
      if (!t.isAlive())
        break;
    }
    Albatross.log("finish call test");

//    r = Albatross.hookClass(AHook2.class, A.class);
//    assert r >= 2;
    try {
      assert A.a() == 2;
    } catch (Exception e) {
      e.printStackTrace();
    }
    try {
      assert (new A()).c() == false;
    } catch (Exception e) {
      e.printStackTrace();
    }
    r = Albatross.unhookClass(AHook.class, A.class);
    assert r >= 2;
    Albatross.log("end short test");
//    r = Albatross.unhookClass(AHook2.class, A.class);
//    assert r >= 2;
  }
}
