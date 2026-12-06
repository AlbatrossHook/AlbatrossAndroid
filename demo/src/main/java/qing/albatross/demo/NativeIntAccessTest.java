package qing.albatross.demo;

import java.lang.reflect.Method;

import qing.albatross.nativehook.Address;

/**
 * 回归：AlbNative 的 readableNative / readInts / writeInts 必须真的有 JNI 实现。
 *
 * <p>这三个方法从 native hook 支持落地起就只有 Java 声明、没有 native 实现，
 * 调用会抛 UnsatisfiedLinkError（开源仓 build_wheel 的 payload 校验此前靠
 * KNOWN_MISSING_NATIVE 白名单把它们压成 warning）。本用例第一次调用就失败，
 * 防止实现再次丢失。
 *
 * <p>三个方法在 core 里是包内可见（demo 不在同一包），只能反射调用；这里同时
 * 钉住签名与语义：readableNative 按 /proc/self/maps 判权限、不实际解引用，
 * readInts/writeInts 与 readBytes/writeBytes 的字节语义一致，非法入参返回
 * null/false 而不是碰非法地址。
 */
public class NativeIntAccessTest {

  private static Method readableNative;
  private static Method readInts;
  private static Method writeInts;

  private static void resolve() throws Exception {
    Class<?> albNative = Class.forName("qing.albatross.nativehook.AlbNative");
    readableNative = albNative.getDeclaredMethod("readableNative", long.class);
    readInts = albNative.getDeclaredMethod("readInts", long.class, int.class);
    writeInts = albNative.getDeclaredMethod("writeInts", long.class, int[].class);
    for (Method method : new Method[]{readableNative, readInts, writeInts}) {
      method.setAccessible(true);
    }
  }

  private static boolean readable(long address) throws Exception {
    return (Boolean) readableNative.invoke(null, address);
  }

  private static int[] readInts(long address, int length) throws Exception {
    return (int[]) readInts.invoke(null, address, length);
  }

  private static boolean writeInts(long address, int[] data) throws Exception {
    return (Boolean) writeInts.invoke(null, address, data);
  }

  public static void test() throws Exception {
    resolve();
    TestRunner.run("writeReadInts", () -> {
      Address address = Address.malloc(16, true);
      assert address != null : "malloc failed";
      try {
        long raw = address.getAddress();
        int[] values = {1, -2, 0x7fffffff, 0x11223344};
        assert writeInts(raw, values) : "writeInts returned false";
        // 经 readBytes(公共 API) 校验落点: 小端第一个 int 是 1
        byte[] bytes = address.readBytes(4);
        assert bytes != null && bytes.length == 4 : "readBytes failed";
        assert bytes[0] == 1 && bytes[1] == 0 && bytes[2] == 0 && bytes[3] == 0
            : "writeInts did not land at the address: " + java.util.Arrays.toString(bytes);
        int[] read = readInts(raw, values.length);
        assert read != null : "readInts returned null";
        for (int i = 0; i < values.length; i++) {
          assert read[i] == values[i] : "index " + i + ": " + read[i] + " != " + values[i];
        }
      } finally {
        address.delete();
      }
    });
    TestRunner.run("readable", () -> {
      Address address = Address.malloc(16, true);
      assert address != null : "malloc failed";
      try {
        assert readable(address.getAddress())
            : "malloc'd memory reported unreadable: 0x"
            + java.lang.Long.toHexString(address.getAddress());
        assert !readable(0) : "null address reported readable";
        assert !readable(1) : "unmapped low address reported readable";
      } finally {
        address.delete();
      }
    });
    TestRunner.run("invalidArguments", () -> {
      Address address = Address.malloc(16, true);
      assert address != null : "malloc failed";
      try {
        long raw = address.getAddress();
        assert readInts(raw, 0) == null : "readInts(len=0) should be null";
        assert readInts(raw, -1) == null : "readInts(len=-1) should be null";
        assert readInts(0, 1) == null : "readInts(null address) should be null";
        assert !writeInts(0, new int[]{1}) : "writeInts(null address) should be false";
        assert !writeInts(raw, null) : "writeInts(null data) should be false";
        assert !writeInts(raw, new int[0]) : "writeInts(empty) should be false";
      } finally {
        address.delete();
      }
    });
  }
}
