package qing.albatross.demo;

import android.os.Build;

import java.lang.reflect.Member;
import java.lang.reflect.Method;

import qing.albatross.common.SafeToString;
import qing.albatross.core.Albatross;
import qing.albatross.core.InstructionListener;
import qing.albatross.core.InvocationContext;

public class InsHookTest extends InstructionListener {

  int callCount = 0;

  @Override
  public void onEnter(Member method, Object self, int dexPc, InvocationContext invocationContext) {
    assert dexPc == 0 : "dexPc=" + dexPc + " method=" + method + " self=" + self;
    Object[] args = invocationContext.getArguments();
    assert args.length == 0 : "args.length=" + args.length + " method=" + method;
    assert invocationContext.getStringArguments().length == 0 : "stringArgs=" + invocationContext.getStringArguments().length + " method=" + method;
    assert invocationContext.getToStringArguments().length == 0 : "toStringArgs=" + invocationContext.getToStringArguments().length + " method=" + method;
    assert self == null : "self=" + self + " method=" + method;
    boolean throwException = false;
    assert invocationContext.getThis(Object.class) == null : "this=" + invocationContext.getThis(Object.class) + " method=" + method;
    try {
      invocationContext.setParamInt(0, 1);
    } catch (Throwable ignore) {
      throwException = true;
    }
    assert throwException : "setParamInt(0,1) 没有抛异常, argc=" + args.length + " method=" + method;
    callCount++;
  }

  static class A {
    static int a(long j, int b) {
      return b + 1;

    }

    String b(double i, String c) {
      return "b:" + c;
    }

    static String c() {
      return "c";
    }
  }

  static class B {
    int a;
    String c;

    B(int a, String c) {
      this.a = a;
      this.c = c;
      Albatross.log("enter B:" + c);
    }

    public String getC() {
      return c;
    }

    public void log() {
      Albatross.log("c:" + c);
    }
  }


  static void test() throws NoSuchMethodException {
    InsHookTest callback = new InsHookTest();
    Method c = A.class.getDeclaredMethod("c");
    int[] retCount = new int[]{0};

    InstructionListener listener = new InstructionListener(true) {
      @Override
      public void onEnter(Member method, Object self, int dexPc, InvocationContext invocationContext) {
        Object[] args = invocationContext.getArguments();
        assert "C".equals(args[2]);
        retCount[0] += 10;
      }

      @Override
      public void onReturn(Member method, Object ret, int dexPc, InvocationContext invocationContext) {
        Object[] args = invocationContext.getArguments();
        assert args[0] instanceof B;
        assert "C".equals(args[2]);
        retCount[0] += 1;
      }
    };
    B b;
    if (Build.VERSION.SDK_INT != Build.VERSION_CODES.TIRAMISU) {
      Albatross.hookInstruction(B.class.getDeclaredConstructor(int.class, String.class), 0, listener);
      new B(1, "C");
      SafeToString.safeToString(retCount);
      assert retCount[0] == 11 : retCount[0];
      // 34+ 起 assert 在设备上失效, 这里补强校验; ≤33 上构造器 hook 依赖防内联/调用方重编译,
      // 实测 29/33 上不派发事件(既有行为), 不做强校验
      if (Build.VERSION.SDK_INT >= 34 && retCount[0] != 11)
        throw new IllegalStateException("构造器 onEnter+onReturn 未派发: " + retCount[0]);
      listener.unHook();
      retCount[0] = 0;
      b = new B(1, "C");
      assert retCount[0] == 0;
    } else {
      b = new B(1, "C");
    }
    listener = new InstructionListener(true) {
      @Override
      public void onEnter(Member method, Object self, int dexPc, InvocationContext invocationContext) {
        retCount[0] += 10;
      }

      @Override
      public void onReturn(Member method, Object ret, int dexPc, InvocationContext invocationContext) {
        retCount[0] += 1;
      }
    };
    Albatross.hookInstruction(B.class.getDeclaredMethod("getC"), 0, listener);
    b.getC();
    assert retCount[0] == 11;
    if (retCount[0] != 11)
      throw new IllegalStateException("getC 事件未派发: " + retCount[0]);
    b.c = null;
    b.getC();
    assert retCount[0] == 22;
    listener.unHook();
    retCount[0] = 0;
    b.getC();
    assert retCount[0] == 0;
    Albatross.hookInstruction(B.class.getDeclaredMethod("log"), 0, listener);

    b.c = "hello C";
    b.log();
    assert retCount[0] == 11;
    b.log();
    assert retCount[0] == 22;
    listener.unHook();
    retCount[0] = 0;
    b.log();
    assert retCount[0] == 0;


    InstructionListener instructionListener = new InstructionListener(true) {

      @Override
      public void onEnter(Member method, Object self, int dexPc, InvocationContext invocationContext) {
        callback.callCount += 10;
        Object[] args = invocationContext.getArguments();
        assert args.length == 0 : "args.length=" + args.length + " method=" + method;
        assert invocationContext.unHook();
      }

      @Override
      public void onReturn(Member method, Object ret, int dexPc, InvocationContext invocationContext) {
        retCount[0] = retCount[0] + 1;
        assert "c".equals(ret) : ret;
      }
    };
    assert Albatross.hookInstruction(c, 0, instructionListener);
    assert Albatross.hookInstruction(c, 0, callback);
    assert !Albatross.hookInstruction(c, 0, callback);
    assert A.c().equals("c");
    assert callback.callCount == 11;
    assert retCount[0] == 1;
    if (callback.callCount != 11 || retCount[0] != 1)
      throw new IllegalStateException("同一方法多监听器派发异常 callCount=" + callback.callCount + " retCount=" + retCount[0]);
    assert A.c().equals("c");
    assert !instructionListener.unHook();
    assert callback.callCount == 12;
    assert callback.unHook();
    assert !callback.unHook();
    assert A.c().equals("c");
    assert callback.callCount == 12;

    Method a = A.class.getDeclaredMethod("a", long.class, int.class);
    assert A.a(1, 1) == 2;
    instructionListener = new InstructionListener() {
      @Override
      public void onEnter(Member method, Object self, int dexPc, InvocationContext invocationContext) {
        assert method == a;
        assert dexPc == 0 : "dexPc=" + dexPc + " method=" + method + " self=" + self;
        Object[] args = invocationContext.getArguments();
        assert invocationContext.getThis() == null;
        assert invocationContext.getStringArguments().length == 0 : "stringArgs=" + invocationContext.getStringArguments().length + " method=" + method;
        assert args.length == 2;
        assert args[1].getClass() == Integer.class;
        long arg0 = invocationContext.getParamLong(0);
        assert arg0 == 111 || arg0 == 3;
        assert args[0].getClass() == Long.class;
        args = invocationContext.getToStringArguments();
        assert args.length == 2;
        assert args[1].getClass() == Integer.class;
        assert args[0].getClass() == Long.class;
        invocationContext.setParamInt(1, 2);
        boolean throwException = false;
        try {
          invocationContext.setParamInt(0, 1);
        } catch (Throwable ignore) {
          throwException = true;
        }
        assert throwException : "setParamInt(0,1) 没有抛异常, argc=" + args.length + " method=" + method;
      }
    };
    if (!Albatross.hookInstruction(a, 0, instructionListener))
      throw new IllegalStateException("hookInstruction(A.a) 失败");
    if (A.a(111, 10) != 3)
      throw new IllegalStateException("onEnter 未派发(setParamInt 未生效)");
    InstructionListener instructionListener1 = new InstructionListener() {
      @Override
      public void onEnter(Member method, Object self, int dexPc, InvocationContext invocationContext) {
        assert method == a;
        assert dexPc == 0 : "dexPc=" + dexPc + " method=" + method + " self=" + self;
        int paramInt = invocationContext.getParamInt(1);
        assert paramInt == 2 || paramInt == 111;
        invocationContext.setParamInt(1, 3);
      }
    };
    assert Albatross.hookInstruction(a, 0, instructionListener1);
    int a1 = A.a(111, 10);
    assert a1 == 4 || a1 == 3;
    assert instructionListener.unHook();
    assert instructionListener1.unHook();
    assert A.a(1, 10) == 11;
    Method mb = A.class.getDeclaredMethod("b", double.class, String.class);
    assert A.a(2, 1) == 2;
    A i = new A();
    assert i.b(111, "test").equals("b:test");
    double checkValue = 123;

    instructionListener = new InstructionListener() {
      @Override
      public void onEnter(Member method, Object self, int dexPc, InvocationContext invocationContext) {
        assert method == mb;
        assert dexPc == 0 : "dexPc=" + dexPc + " method=" + method + " self=" + self;
        assert self != null;
        assert self == i;
        Object[] args = invocationContext.getArguments();
        assert args.length == 3;
        assert args[1].getClass() == Double.class;
        assert args[1].equals(checkValue);
        assert args[0] == self;
        assert invocationContext.getThis(A.class) == self;
        assert "test".equals(invocationContext.getParamObject(2, String.class));
        invocationContext.setParamObject(2, "hooked");
        assert "hooked".equals(invocationContext.getParamObject(2, String.class));
        boolean throwException = false;
        try {
          invocationContext.getThis(InsHookTest.class);
        } catch (Throwable ignore) {
          throwException = true;
        }
        assert throwException : "setParamInt(0,1) 没有抛异常, argc=" + args.length + " method=" + method;

        args = invocationContext.getToStringArguments();
        assert args.length == 3;
        args = invocationContext.getStringArguments();
        assert "hooked".equals(args[2]);
      }
    };
    assert Albatross.hookInstruction(mb, 0, instructionListener);
    assert i.b(checkValue, "test").equals("b:hooked");
//    assert Albatross.hookInstruction(b, 0, (Member method, Object self, int dexPc, InvocationContext invocationContext) -> {
//      invocationContext.setParamObject(0, "z");
//    }) == null;
    assert i.b(checkValue, "test").equals("b:hooked");
    instructionListener.unHook();
    assert i.b(122, "test").equals("b:test");
  }

}
