package qing.albatross.demo;

import java.util.Arrays;

import qing.albatross.common.SafeToString;

public class SafeToStringTest {

  public static void test() {
    Object[] array = {
        "正常字符串",
        123,
        null,
        new Object(),
        new Object() {
          @Override
          public String toString() {
            throw new RuntimeException("故意抛出的异常");
          }
        }
    };
    String s = SafeToString.arrayToString(array);
    String s1 = SafeToString.safeToString(array);
    assert s.equals(s1);
    StringBuilder sb = new StringBuilder();
    String s211 = SafeToString.safeToString(sb, array, s1.length(), 512).toString();
    assert s211.equals(s1);
    sb.setLength(0);
    String s11 = SafeToString.safeToString(sb, array, 512, 2).toString();
    assert !s11.equals(s1);
    sb.setLength(0);
    String s12 = SafeToString.safeToString(sb, array, 12, 512).toString();
    assert !s12.equals(s1);
    try {
      System.out.println("Arrays.toString方法: " + Arrays.toString(array));
      assert false;
    } catch (RuntimeException ignore) {
    }
    int[] a = new int[]{1, 2, 3, 4, 5};
    byte[] b = new byte[]{1, 2, 3, 4, 5};
    String s2 = SafeToString.safeToString(a);
    String s3 = SafeToString.safeToString(b);
    assert s3.equals(s2);
    sb.setLength(0);
    String s4 = SafeToString.safeToString(sb, b, s3.length(), 512).toString();
    assert s4.equals(s3);

    sb.setLength(0);
    String s21 = SafeToString.safeToString(sb, a, 512, 3).toString();
    sb.setLength(0);
    String s31 = SafeToString.safeToString(sb, b, 512, 3).toString();
    assert s31.equals(s21);
    assert !s31.equals(s3);
    sb.setLength(0);
    String s41 = SafeToString.safeToString(sb, b, 10, 512).toString();
    sb.setLength(0);
    String s51 = SafeToString.safeToString(sb, b, 10, 3).toString();
    assert !s41.equals(s51);
  }
}
