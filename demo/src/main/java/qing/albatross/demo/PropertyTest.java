package qing.albatross.demo;

import android.os.Build;

import qing.albatross.core.Albatross;
import qing.albatross.core.PropertySet;
import qing.albatross.demo.hook.SystemPropertiesCachedH;
import qing.albatross.demo.hook.SystemPropertiesH;
import qing.albatross.exception.AlbatrossErr;

public class PropertyTest {
  static native String getProperty(String prop);


  public static void test() throws AlbatrossErr {
    Albatross.hookClass(SystemPropertiesH.class);
    String prop = "gsm.sim.operator.numeric";
    String numeric = SystemPropertiesH.get(prop);
    String nativeGet = getProperty(prop);
    // Android 13+ 框架会缓存 native_find 的 prop_info 句柄；这里在覆盖之前拿到真实
    // 句柄，覆盖后用它读——只有 read_callback 这一层能把值换掉（find 钩子帮不上忙）。
    long cachedHandle = 0;
    if (Build.VERSION.SDK_INT >= 33) {
      Albatross.hookClass(SystemPropertiesCachedH.class);
      cachedHandle = SystemPropertiesCachedH.native_find(prop);
    }
    PropertySet.resetProperty(prop, "46012");
    String numeric2 = SystemPropertiesH.get(prop);
    String number3 = getProperty(prop);
    assert numeric2.equals("46012") : "get:" + numeric2;
    assert "46012".equals(number3) : "get:" + number3;
    if (cachedHandle != 0) {
      String cached = SystemPropertiesCachedH.native_get(cachedHandle);
      assert "46012".equals(cached) : "cached:" + cached;
    }
    prop = "http.proxyHost";
    String v1 = System.getProperty(prop);
    PropertySet.resetSystemProperty(prop, "localhost");
    String v2 = System.getProperty(prop);
    String v3 = System.getProperty(prop, "test");
    assert "localhost".equals(v2) : "prop:" + v2;
    assert "localhost".equals(v3) : "prop:" + v3;
    // 同一属性的二次重置必须生效（旧实现 computeIfAbsent 会静默丢弃后续的值）
    String resetProp = "gsm.sim.operator.alpha";
    PropertySet.resetProperty(resetProp, "first");
    PropertySet.resetProperty(resetProp, "second");
    assert "second".equals(SystemPropertiesH.get(resetProp)) : "reset:" + SystemPropertiesH.get(resetProp);
  }

}
