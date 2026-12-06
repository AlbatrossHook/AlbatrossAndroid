package qing.albatross.demo.race;

import qing.albatross.annotation.MethodHook;

/** RaceTarget1 的镜像 hooker（实例方法：走 SetObjectClass 的 super 清零写路径）。 */
public class RaceHooker1 {

  @MethodHook
  public int compute(int x) {
    return x + 101;
  }

  @MethodHook
  public String tag() {
    return "hooked1";
  }
}
