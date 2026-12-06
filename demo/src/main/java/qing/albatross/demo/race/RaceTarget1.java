package qing.albatross.demo.race;

/**
 * MethodBindRaceTest 的靶子之一。
 *
 * <p>放在独立包里、由用例每轮用**新的 DexClassLoader** 重新加载：每次加载都产生新的
 * Class 对象（年轻、会被并发复制 GC 搬移），装钩期对 Class 的引用写才有可打的窗口。
 */
public class RaceTarget1 {

  public int compute(int x) {
    return x + 1;
  }

  public String tag() {
    return "t1";
  }
}
