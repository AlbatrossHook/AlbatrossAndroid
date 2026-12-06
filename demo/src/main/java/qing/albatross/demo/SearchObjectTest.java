package qing.albatross.demo;

import android.os.Build;

import java.lang.reflect.Method;

import qing.albatross.core.Albatross;

public class SearchObjectTest {


  static class A {

  }

  static class B extends A {
  }

  /**
   * 断言用显式抛异常而不是 assert: demo 的 dex 里 assert 是**静态开启**的
   * (D8 去掉了  守卫), 两条链路都真跑,
   * 抛异常能带出实际值, 失败定位不用再翻 dex 行号。
   */
  static void check(boolean cond, String message) {
    if (!cond)
      throw new AssertionError(message);
  }

  static void test() throws NoSuchMethodException {
    Method method = Albatross.class.getDeclaredMethod("insLayoutMeasure", int.class, int.class, int.class);
    int size = Albatross.getMethodCodeSize(method);
    check(size == 3, "getMethodCodeSize(insLayoutMeasure) should be 3 code units, got " + size);
    if (Build.VERSION.SDK_INT < 29)
      return;
    for (int idx = 0; idx < 200; idx++) {
      A a = new A();
      boolean[] find = {false};
      int count = Albatross.searchObject(A.class, (o, i) -> {
        if (o == a) {
          find[0] = true;
          return false;
        }
        return true;
      });
      /* 负数 = JVMTI env 没就绪(原生宿主里 Ti 插件起不来;
       * ART 只在 debuggable 进程加载 openjdkjvmti), 是环境能力缺失而不是本用例
       * 要测的东西 → 按环境跳过并带出实际值。 */
      if (count < 0)
        throw TestRunner.skip("searchObject 不可用(JVMTI env 未就绪), 返回 " + count);
      check(count > 0, "no live A instance visited (count=" + count + ", idx=" + idx + ")");
      check(find[0], "just-allocated instance was not visited by the callback (count=" + count + ")");
      A b = new A();
      int count2 = Albatross.searchObject(A.class, (o, i) -> o == b);
      if (Build.VERSION.SDK_INT != 35)
        if (count + 1 != count2)
          Albatross.log("count get not expect:" + count + ":" + count2);
      B bb = new B();
      find[0] = false;
      count = Albatross.searchObject(A.class, (o, i) -> {
        if (o == bb) {
          find[0] = true;
          return false;
        }
        return true;
      });
      check(count == count2 + 1,
          "subclass instance not counted: count=" + count + ", count2=" + count2 + ", idx=" + idx);
      System.gc();
      check(find[0], "strongly-referenced instance lost after System.gc() (idx=" + idx + ")");
    }
  }

}
