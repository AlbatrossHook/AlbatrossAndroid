package qing.albatross.demo.race;

/** MethodBindRaceTest 的靶子之二（与 1 同形、常量不同：避免内联/去重干扰）。 */
public class RaceTarget2 {

  public int compute(int x) {
    return x + 2;
  }

  public String tag() {
    return "t2";
  }
}
