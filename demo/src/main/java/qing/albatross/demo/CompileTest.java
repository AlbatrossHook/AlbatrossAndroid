package qing.albatross.demo;

import android.content.Intent;

import qing.albatross.annotation.ArgumentType;
import qing.albatross.annotation.ExecutionOption;
import qing.albatross.annotation.ConstructorBackup;
import qing.albatross.annotation.TargetClass;
import qing.albatross.core.Albatross;
import qing.albatross.exception.AlbatrossErr;
import qing.albatross.reflection.ConstructorDef;

public class CompileTest {

  @TargetClass(Intent.class)
  static class IntentH {
    @ConstructorBackup(targetExec = ExecutionOption.AOT)
    private native void init(String action);

    @ArgumentType(String.class)
    static ConstructorDef<Intent> constructor;

  }


  static void test(boolean hook) throws AlbatrossErr {
    if (hook) {
      Albatross.hookClass(IntentH.class);
    }
    assert IntentH.constructor != null;
    new Intent("demo_action");
    long compiledCode = Albatross.entryPointFromQuickCompiledCode(IntentH.constructor.getConstructor());
    Albatross.log("Intent constructor entryPoint:" + compiledCode);
  }

}
