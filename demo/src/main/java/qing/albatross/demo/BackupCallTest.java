package qing.albatross.demo;

import qing.albatross.annotation.MethodHookBackup;
import qing.albatross.annotation.TargetClass;
import qing.albatross.core.Albatross;
import qing.albatross.exception.AlbatrossErr;

public class BackupCallTest {

  public static class A {
    int b(int i) {
      return i + 1;
    }
  }

  @TargetClass(A.class)
  public static class B {
    @MethodHookBackup
    private int b(int i) {
      return b(i - 1);
    }
  }

  public static void test() throws AlbatrossErr {
    Albatross.hookClass(B.class);
    A a = new A();
    int v = a.b(1000);
    assert v == 1000;
  }
}
