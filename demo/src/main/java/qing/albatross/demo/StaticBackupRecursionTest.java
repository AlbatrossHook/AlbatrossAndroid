package qing.albatross.demo;

import java.util.concurrent.atomic.AtomicInteger;

import qing.albatross.annotation.MethodHook;
import qing.albatross.annotation.StaticMethodBackup;
import qing.albatross.annotation.StaticMethodHookBackup;
import qing.albatross.annotation.TargetClass;
import qing.albatross.core.Albatross;

/**
 * 静态方法 backup hook 的回归用例（bug-static-backup-java-call-recursion-20261017）：
 * 目标类在装钩时未初始化、或"已初始化但可见化(FixupStaticTrampolines)还没跑完"时，
 * 方法的入口是 per-method 的 resolution trampoline。装钩会把它换成 hook 跳板；如果
 * backup 跳板直接以 resolution trampoline 为目标，trampoline 解析后按"方法当前 entry"
 * 分发，就会落回 hook 跳板 —— 表现为 hook 自己递归自己（真机上 126 层、栈全是 hook 帧）。
 *
 * <p>正确行为：Java 调用只进 hook 一次，backup 拿到原方法返回值；目标类的 {@code <clinit>}
 * 由 backup 调用触发（原方法体读到的是初始化后的静态字段）。
 *
 * <p>用例覆盖：组合注解（hook 兼 backup）与显式 {@code $Backup} 两种写法各一条未初始化
 * 目标；另外两条构造"入口快照是 resolution stub"的窗口（先初始化再装钩、用 native 自旋
 * 把类卡在 kInitialized-but-not-visibly-initialized）；最后一条把未初始化装钩的目标推到
 * 完全可见后打热调用，钉住"backup 跳板在可见化/JIT 之后仍指对目标"。
 */
public class StaticBackupRecursionTest {

  static final AtomicInteger comboHookCalls = new AtomicInteger();
  static final AtomicInteger explicitHookCalls = new AtomicInteger();
  static final AtomicInteger initializedHookCalls = new AtomicInteger();
  static final AtomicInteger pendingHookCalls = new AtomicInteger();
  static final AtomicInteger afterVisibilityHookCalls = new AtomicInteger();

  /** 组合注解的目标：test() 第一次引用它之前不能初始化。 */
  public static class Target {
    static final String PREFIX;

    static {
      PREFIX = "orig";
    }

    public static String value(String s) {
      return PREFIX + ":" + s;
    }
  }

  @TargetClass(className = "qing.albatross.demo.StaticBackupRecursionTest$Target")
  public static class TargetHook {
    @StaticMethodHookBackup
    public static String value(String s) {
      comboHookCalls.incrementAndGet();
      // 同名调用 = backup（@StaticMethodHookBackup 把 hook 方法本身当 backup）
      return "hook(" + value(s) + ")";
    }
  }

  /** 显式 $Backup 写法的目标。 */
  public static class Target2 {
    static final String PREFIX;

    static {
      PREFIX = "orig2";
    }

    public static String value2(String s) {
      return PREFIX + ":" + s;
    }
  }

  @TargetClass(className = "qing.albatross.demo.StaticBackupRecursionTest$Target2")
  public static class Target2Hook {
    @StaticMethodBackup
    private static native String value2$Backup(String s);

    @MethodHook(isStatic = true)
    public static String value2$Hook(String s) {
      explicitHookCalls.incrementAndGet();
      return "hook2(" + value2$Backup(s) + ")";
    }
  }

  /** 已初始化（但可能尚未 visibly-initialized）的目标：复现 MethodRecord 陈旧路径。 */
  public static class Target3 {
    static final String PREFIX;

    static {
      PREFIX = "orig3";
    }

    public static String value3(String s) {
      return PREFIX + ":" + s;
    }
  }

  @TargetClass(className = "qing.albatross.demo.StaticBackupRecursionTest$Target3")
  public static class Target3Hook {
    @StaticMethodHookBackup
    public static String value3(String s) {
      initializedHookCalls.incrementAndGet();
      return "hook3(" + value3(s) + ")";
    }
  }

  /**
   * 已初始化、但可见化（FixupStaticTrampolines）被 native 自旋挡在 checkpoint 外：
   * MethodRecord 快照到的入口仍是 resolution stub，而 backup 跳板建好之前类就会可见化，
   * 之后不会再有 fixup 来修跳板。
   */
  public static class Target4 {
    static final String PREFIX;

    static {
      PREFIX = "orig4";
    }

    public static String value4(String s) {
      return PREFIX + ":" + s;
    }
  }

  @TargetClass(className = "qing.albatross.demo.StaticBackupRecursionTest$Target4")
  public static class Target4Hook {
    @StaticMethodHookBackup
    public static String value4(String s) {
      pendingHookCalls.incrementAndGet();
      return "hook4(" + value4(s) + ")";
    }
  }

  /**
   * 用例 5 的目标：装钩时未初始化，装完钩后由第一次调用触发初始化，再被推到"完全可见"。
   * 之后打一轮热调用，验证 backup 跳板在可见化（以及 JIT 介入）之后仍然指对目标 ——
   * 指错（resolution stub / 旧 hook 跳板）就会递归回 hook，次数翻倍或直接崩。
   */
  public static class Target5 {
    public static String value5(String s) {
      return "orig5:" + s;
    }
  }

  @TargetClass(className = "qing.albatross.demo.StaticBackupRecursionTest$Target5")
  public static class Target5Hook {
    @StaticMethodBackup
    private static native String value5$Backup(String s);

    @MethodHook(isStatic = true)
    public static String value5$Hook(String s) {
      afterVisibilityHookCalls.incrementAndGet();
      return "hook5(" + value5$Backup(s) + ")";
    }
  }

  private static native void spinNative(int ms);

  public static void test() {
    TestRunner.run("comboAnnotationUninitializedTarget", () -> {
      int r = Albatross.hookClass(TargetHook.class);
      if (r <= 0) {
        throw new AssertionError("hookClass(TargetHook) -> " + r);
      }
      // 第一次引用 Target：先走已安装的 hook 跳板，目标类此时仍未初始化
      String v = Target.value("x");
      int calls = comboHookCalls.get();
      if (calls != 1) {
        throw new AssertionError("hook 递归调用 " + calls + " 次（期望 1 次），value=" + v);
      }
      if (!"hook(orig:x)".equals(v)) {
        throw new AssertionError("backup 返回值不对: " + v);
      }
    });

    TestRunner.run("explicitBackupUninitializedTarget", () -> {
      int r = Albatross.hookClass(Target2Hook.class);
      if (r <= 0) {
        throw new AssertionError("hookClass(Target2Hook) -> " + r);
      }
      String v = Target2.value2("x");
      int calls = explicitHookCalls.get();
      if (calls != 1) {
        throw new AssertionError("hook 递归调用 " + calls + " 次（期望 1 次），value=" + v);
      }
      if (!"hook2(orig2:x)".equals(v)) {
        throw new AssertionError("backup 返回值不对: " + v);
      }
    });

    TestRunner.run("initializedBeforeHook", () -> {
      // 先初始化目标类，再装钩：命中"类已 kInitialized 但可见化(FixupStaticTrampolines)还没跑完"
      // 的窗口时，MethodRecord 里的入口快照是 resolution stub，而类可见化之后不会再修跳板。
      Class.forName("qing.albatross.demo.StaticBackupRecursionTest$Target3", true,
          StaticBackupRecursionTest.class.getClassLoader());
      int r = Albatross.hookClass(Target3Hook.class);
      if (r <= 0) {
        throw new AssertionError("hookClass(Target3Hook) -> " + r);
      }
      String v = Target3.value3("x");
      int calls = initializedHookCalls.get();
      if (calls != 1) {
        throw new AssertionError("hook 递归调用 " + calls + " 次（期望 1 次），value=" + v);
      }
      if (!"hook3(orig3:x)".equals(v)) {
        throw new AssertionError("backup 返回值不对: " + v);
      }
    });

    TestRunner.run("pendingVisibilityBeforeHook", () -> {
      Thread spinner = new Thread(() -> spinNative(1500), "alb-visibility-spin");
      spinner.start();
      Thread.sleep(150);
      // 初始化目标类：可见化 checkpoint 被 native 自旋挡住，类停在 kInitialized
      Class.forName("qing.albatross.demo.StaticBackupRecursionTest$Target4", true,
          StaticBackupRecursionTest.class.getClassLoader());
      // 在窗口内装钩；装钩里的 MakeInitializedClassesVisiblyInitialized(wait=1) 会等自旋结束
      int r = Albatross.hookClass(Target4Hook.class);
      if (r <= 0) {
        throw new AssertionError("hookClass(Target4Hook) -> " + r);
      }
      String v = Target4.value4("x");
      spinner.join(5000);
      int calls = pendingHookCalls.get();
      if (calls != 1) {
        throw new AssertionError("hook 递归调用 " + calls + " 次（期望 1 次），value=" + v);
      }
      if (!"hook4(orig4:x)".equals(v)) {
        throw new AssertionError("backup 返回值不对: " + v);
      }
    });

    TestRunner.run("backupAfterVisibility", () -> {
      // 目标类此刻未初始化：装钩走 ENTRY_RESOLUTION 分支，backup 跳板先用解释器桥过渡，
      // 并登记到 toFixMethods 等"可见化时的 FixupStaticTrampolines"升级。
      int r = Albatross.hookClass(Target5Hook.class);
      if (r <= 0) {
        throw new AssertionError("hookClass(Target5Hook) -> " + r);
      }
      // 第一次调用：触发 <clinit>，走 hook → backup（解释器桥）
      String first = Target5.value5("a");
      if (afterVisibilityHookCalls.get() != 1) {
        throw new AssertionError("首次调用 hook 次数 " + afterVisibilityHookCalls.get() + "（期望 1 次）");
      }
      if (!"hook5(orig5:a)".equals(first)) {
        throw new AssertionError("backup 返回值不对: " + first);
      }
      // 推到完全可见：≤14 这里会跑 FixupStaticTrampolines 的 backup 升级；15+ 该分支
      // 被 LTO 内联掉、永不执行（backup 一直是解释器桥，功能仍正确）。
      Albatross.ensureClassInitialized(Target5.class);
      // 可见化/JIT 之后再打一轮热调用：跳板若指回 resolution stub 会递归（计数翻倍），
      // 若 hook 被可见化覆盖则会丢事件（计数偏少）。
      int n = 2000;
      for (int i = 0; i < n; i++) {
        String v = Target5.value5("v" + i);
        if (!("hook5(orig5:v" + i + ")").equals(v)) {
          throw new AssertionError("第 " + i + " 次调用结果异常: " + v);
        }
        if (i % 500 == 0) {
          System.gc();
        }
      }
      int calls = afterVisibilityHookCalls.get();
      if (calls != n + 1) {
        throw new AssertionError("hook 调用次数 " + calls + "（期望 " + (n + 1)
            + "：多了=backup 递归回 hook，少了=hook 被覆盖/丢失）");
      }
      int count = Albatross.getMethodHookCount(Target5.class.getDeclaredMethod("value5", String.class));
      if (count != 1) {
        throw new AssertionError("热调用后方法上 hook 数应为 1，实际 " + count);
      }
      Albatross.unhookClass(Target5Hook.class);
      String after = Target5.value5("b");
      if (!"orig5:b".equals(after)) {
        throw new AssertionError("unhook 后应恢复原实现: " + after);
      }
      if (afterVisibilityHookCalls.get() != n + 1) {
        throw new AssertionError("unhook 后不应再进 hook，实际 " + afterVisibilityHookCalls.get());
      }
    });
  }
}
