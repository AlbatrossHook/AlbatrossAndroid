package qing.albatross.demo.hook;


import qing.albatross.annotation.StaticMethodBackup;
import qing.albatross.annotation.TargetClass;

/**
 * Android 13+ 的 SystemProperties 支持先 native_find 拿到 prop_info 句柄，
 * 再用 native_get(long) 反复读（框架内部会缓存句柄）。这里用镜像类把它暴露给
 * PropertyTest，验证"句柄早于属性覆盖被缓存"时覆盖仍然生效（read_callback 层）。
 */
@TargetClass(className = "android.os.SystemProperties")
public class SystemPropertiesCachedH {

  @StaticMethodBackup
  public static native long native_find(String name);

  @StaticMethodBackup
  public static native String native_get(long handle);

}
