package qing.albatross.demo;

import qing.albatross.core.Albatross;

public class InterfaceTest {

  public @interface SPM {
    String page() default "";

    String path() default "";

    String value() default "0.0.0.0";
  }

  public static void test() throws NoSuchMethodException {
    Albatross.entryPointFromQuickCompiledCode(SPM.class.getDeclaredMethod("page"));
  }


}
