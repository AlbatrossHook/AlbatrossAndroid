package qing.albatross.demo.hook;


import qing.albatross.annotation.StaticMethodBackup;
import qing.albatross.annotation.TargetClass;

@TargetClass(className = "android.os.SystemProperties")
public class SystemPropertiesH {

  @StaticMethodBackup
  public static native void set(String key, String val);


  @StaticMethodBackup
  public static native String get(String key);

}
