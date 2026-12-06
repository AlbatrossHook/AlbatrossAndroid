package qing.albatross.demo.race;

/**
 * 无注解裸类：只用 {@code Albatross.addAssignableHooker(bare, target)} 触发
 * setHookerAssignableNative 的 super 清零写（与 hookClass 的写点同族、入口不同）。
 */
public class RaceBare {

  public int v() {
    return 7;
  }
}
