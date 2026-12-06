package qing.albatross.core;

import static qing.albatross.core.Albatross.registerPropertyNative;

import android.util.ArrayMap;

import java.util.Map;

import qing.albatross.annotation.StaticMethodHookBackup;
import qing.albatross.exception.AlbatrossErr;

public class PropertySet {

  static Map<String, String> replaceProperties = new ArrayMap<>();

  static Map<String, String> replaceSystemProperties = new ArrayMap<>();

  public static void resetProperty(String prop, String value) {
    // 同一属性可以被反复重置（插件按需改值）：native 侧支持原地更新，
    // 不要用 computeIfAbsent 把第一次的值缓存下来、后续调用静默丢弃。
    replaceProperties.put(prop, value);
    registerPropertyNative(prop, value);
  }

  static class SystemH {
    static Class<?> Class;

    @StaticMethodHookBackup
    static String getProperty(String key, String def) {
      if (replaceSystemProperties.containsKey(key)) {
        return replaceSystemProperties.get(key);
      }
      return getProperty(key, def);
    }

    @StaticMethodHookBackup
    static String getProperty(String key) {
      if (replaceSystemProperties.containsKey(key)) {
        return replaceSystemProperties.get(key);
      }
      return getProperty(key);
    }
  }


  public static void resetSystemProperty(String prop, String value) {
    if (SystemH.Class == null) {
      try {
        int r = Albatross.hookClass(SystemH.class, System.class);
        assert r == 3;
      } catch (AlbatrossErr e) {
        return;
      }
    }
    replaceSystemProperties.put(prop, value);
  }


}
