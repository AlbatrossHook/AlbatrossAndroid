package qing.albatross.demo;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.view.Window;

import java.util.Map;

import qing.albatross.annotation.ArgumentType;
import qing.albatross.annotation.ArgumentTypeName;
import qing.albatross.annotation.ArgumentTypeSlot;
import qing.albatross.annotation.ExecutionOption;
import qing.albatross.annotation.MethodBackup;
import qing.albatross.annotation.TargetClass;
import qing.albatross.core.Albatross;
import qing.albatross.exception.AlbatrossErr;
import qing.albatross.reflection.MethodDef;

@TargetClass(value = Activity.class, targetExec = ExecutionOption.DO_NOTHING)
public class ActivityHook {
  //  boolean mResumed;
//  @MethodBackup
//  @MethodHook
//  private void onCreate(Bundle savedInstanceState) {
//    assert mResumed = false;
//    onCreate(savedInstanceState);
//    assert mResumed == true;
//  }
  public static Map<Object, String> exceptions;

  @MethodBackup
  private native void onCreate(Bundle savedInstanceState);

  @ArgumentTypeSlot
  public static MethodDef<Void> onCreate;

  @ArgumentTypeSlot("getIntent")
  public static MethodDef<Object> getIntentMethod;

  public static MethodDef<Window> getWindow;

  public static MethodDef<Object> onSaveInstanceState;

  @MethodBackup
  private native Intent getIntent();


  @MethodBackup
  private native boolean onResume();

  @ArgumentTypeSlot
  public static MethodDef<Void> onResume;


  @ArgumentType(value = int.class, className = "android.content.Context")
  static MethodDef<Drawable> getDrawable;

  @ArgumentTypeName(value = {}, targetClass = Context.class)
  static MethodDef<String> getPackageName;

  static class ActivityHook2 {
    @ArgumentType(value = int.class, className = "android.content.Context")
    static MethodDef<Drawable> getDrawable;

    @ArgumentTypeName(value = {}, targetClass = Context.class)
    static MethodDef<String> getPackageName;

  }

  public static void test(boolean hook) throws AlbatrossErr {
    Albatross.log("Activity hook begin");
    if (hook){
      assert Albatross.hookClass() >= 5;
      Albatross.hookClass(ActivityHook2.class);
      assert ActivityHook2.getDrawable != null;
      assert ActivityHook2.getDrawable.method.getDeclaringClass() == Context.class;
      assert ActivityHook2.getPackageName != null;
      assert ActivityHook2.getPackageName.method.getDeclaringClass() == Context.class;
    }
    else
      assert Albatross.hookClass() == Albatross.CLASS_ALREADY_HOOK;

    assert ActivityHook.getDrawable != null;
    assert ActivityHook.getDrawable.method.getDeclaringClass() == Context.class;

    assert ActivityHook.getPackageName != null;
    assert ActivityHook.getPackageName.method.getDeclaringClass() == Context.class;

    assert ActivityHook.onCreate != null;
    assert ActivityHook.getIntentMethod != null;
    assert ActivityHook.getWindow != null;
    assert ActivityHook.onSaveInstanceState == null;
    assert ActivityHook.onResume == null;
    Albatross.log("Activity hook end");
  }

}
