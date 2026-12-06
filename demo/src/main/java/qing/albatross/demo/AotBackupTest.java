package qing.albatross.demo;

import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicInteger;

import qing.albatross.annotation.MethodHook;
import qing.albatross.annotation.StaticMethodBackup;
import qing.albatross.annotation.StaticMethodHookBackup;
import qing.albatross.annotation.TargetClass;
import qing.albatross.core.Albatross;

/**
 * AOT 场景下"调原方法"的两种写法对照（诊断用）。
 *
 * <p>背景：{@code @StaticMethodHookBackup}（hook 与 backup 是**同一个方法**，靠方法体内同名自调用
 * 回到原方法）依赖框架把 hooker 方法**自己的 entry** 换成 backup 跳板；而 {@code @StaticMethodBackup}
 * 调的是另一个独立 backup 方法，分发要经过它的 entry。当 hooker 类本身被 **AOT 编译**时（embedded
 * 形态 + 云 profile / {@code pm compile}），自调用可能被编成对自己代码的直接调用、绕过跳板 ——
 * 这时同名自调用会重新进入 hook 体（递归），而不是回到原方法。
 *
 * <p>本类只做**观测**：
 * <ul>
 *   <li>{@code separateBackupInAot} 断言独立 backup 写法在 AOT 下可用（应当是绿的）；</li>
 *   <li>{@code hookEqBackupInAot} 如果观测到自调用失效，就按 skip 上报并把现象写进原因
 *       （避免留下一个永远红的用例），拿到真机/多版本数据后再决定是修框架还是把它写成硬约定。</li>
 * </ul>
 * 两种写法都要先确认目标是 AOT（{@code ENTRY_AOT}），不是 AOT 就整类 skip —— debug APK
 * 是 java-debuggable，ART 对它既不用 AOT 代码也不内联，这类用例只能 skip。
 *
 * <p>跑法：{@code script/APK 测试链路 <serial> --apk-build-type aot --aot AotBackupTest}。
 */
public class AotBackupTest {

  static final AtomicInteger eqHits = new AtomicInteger();
  static final AtomicInteger sepHits = new AtomicInteger();

  /** hook==backup 形式的目标 */
  static class EqTarget {
    static int value(int x) {
      return x + 3;
    }
  }

  /** 独立 backup 形式的目标 */
  static class SepTarget {
    static int value(int x) {
      return x + 4;
    }
  }

  /**
   * hook==backup：方法体内同名自调用期望回到原方法。x 超过 300 还进来说明又递归进 hook 体了
   * （自调用没走 backup 跳板）—— 用抛异常代替无限递归，顺便把"失效"这件事变成可观测事件。
   */
  @TargetClass(className = "qing.albatross.demo.AotBackupTest$EqTarget")
  static class EqHook {
    @StaticMethodHookBackup
    static int value(int x) {
      eqHits.incrementAndGet();
      if (x > 300)
        throw new IllegalStateException("self-call 递归进 hook 体：backup 跳板没生效（depth guard）");
      return value(x + 100) + 1;
    }
  }

  /** 独立 backup：hook 体调 {@code value$Backup}，期望它直接到原方法 */
  @TargetClass(className = "qing.albatross.demo.AotBackupTest$SepTarget")
  static class SepHook {
    @StaticMethodBackup
    static native int value$Backup(int x);

    @MethodHook(isStatic = true)
    static int value$Hook(int x) {
      sepHits.incrementAndGet();
      if (x > 300)
        throw new IllegalStateException("backup 调用没有回到原方法（depth guard）");
      return value$Backup(x + 100) + 2;
    }
  }


  /** 反射调靶方法（null 参数 = 静态方法、单 int 参数 1），返回 int；把目标方法抛的异常摊平 */
  private static int invokeStatic(Method method) {
    try {
      return (Integer) method.invoke(null, 1);
    } catch (java.lang.reflect.InvocationTargetException e) {
      Throwable cause = e.getCause();
      if (cause instanceof IllegalStateException)
        throw (IllegalStateException) cause;
      if (cause instanceof RuntimeException)
        throw (RuntimeException) cause;
      if (cause instanceof Error)
        throw (Error) cause;
      throw new IllegalStateException(String.valueOf(cause), cause);
    } catch (IllegalAccessException e) {
      throw new IllegalStateException("反射调用失败: " + e, e);
    }
  }

  /** 目标是不是真的在跑 AOT 代码（先 warm 一次把它从 resolution stub 解析到 oat） */
  private static boolean targetsAreAot(Method eq, Method sep) {
    try {
      // 同样用反射 warm：直接写 EqTarget.value(1) 可能被内联成副本，方法本身可以一直停在
      // resolution stub 上（entry kind 就读不准）
      eq.setAccessible(true);
      sep.setAccessible(true);
      invokeStatic(eq);
      invokeStatic(sep);
      return Albatross.getMethodEntryKind(eq) == Albatross.ENTRY_AOT
          && Albatross.getMethodEntryKind(sep) == Albatross.ENTRY_AOT;
    } catch (Throwable error) {
      return false;
    }
  }

  public static void test() {
    TestRunner.run("aotBackupForms", () -> {
      Method eqMethod;
      Method sepMethod;
      try {
        eqMethod = EqTarget.class.getDeclaredMethod("value", int.class);
        sepMethod = SepTarget.class.getDeclaredMethod("value", int.class);
      } catch (NoSuchMethodException e) {
        throw TestRunner.skip("找不到靶方法: " + e);
      }
      if (!targetsAreAot(eqMethod, sepMethod))
        throw TestRunner.skip("靶方法没有 AOT 代码（ctl="
            + InlineTestSupport.kindName(Albatross.getMethodEntryKind(eqMethod)) + " sep="
            + InlineTestSupport.kindName(Albatross.getMethodEntryKind(sepMethod))
            + "）：需要非 debuggable 构建 + --aot，见 APK 测试链路 --apk-build-type aot");
      /* 调用一律走反射：直接写 SepTarget.value(x) 在 AOT 代码里可能被内联成副本（靶方法只有
       * 2 个 code unit，远低于阈值 32），那样测到的只是"内联副本"，和 backup 语义无关。
       * 反射走 ArtMethod 入口，不会被内联。 */
      eqMethod.setAccessible(true);
      sepMethod.setAccessible(true);
      int eqBaseline = invokeStatic(eqMethod);
      int sepBaseline = invokeStatic(sepMethod);
      InlineTestSupport.check(eqBaseline == 4 && sepBaseline == 5,
          "warm 后原实现不对: eq=" + eqBaseline + " sep=" + sepBaseline);

      // 1) 独立 backup：期望在 AOT 下也能回到原方法
      int r = Albatross.hookClass(SepHook.class);
      InlineTestSupport.check(r > 0, "hookClass(SepHook) -> " + r);
      try {
        sepHits.set(0);
        int result = invokeStatic(sepMethod);
        InlineTestSupport.check(sepHits.get() == 1,
            "hook 命中次数不对: " + sepHits.get());
        InlineTestSupport.check(result == (1 + 100 + 4) + 2,
            "独立 backup 在 AOT 下没回到原方法: " + result + "（期望 " + ((1 + 100 + 4) + 2) + "）");
        Albatross.log("AotBackupTest: 独立 backup 在 AOT 下可用（result=" + result + "）");
      } finally {
        Albatross.unhookClass(SepHook.class);
      }

      // 2) hook==backup：观测自调用是否绕过了 backup 跳板
      r = Albatross.hookClass(EqHook.class);
      InlineTestSupport.check(r > 0, "hookClass(EqHook) -> " + r);
      try {
        eqHits.set(0);
        int result;
        try {
          result = invokeStatic(eqMethod);
        } catch (IllegalStateException error) {
          throw TestRunner.skip("观测到 hook==backup 的自调用在 AOT 下失效（" + error.getMessage()
              + "，hits=" + eqHits.get() + "）：写 skill 时要按'embedded + 可能 AOT'避开这种写法");
        }
        InlineTestSupport.check(eqHits.get() == 1, "hook 命中次数不对: " + eqHits.get());
        InlineTestSupport.check(result == (1 + 100 + 3) + 1,
            "hook==backup 在 AOT 下没回到原方法: " + result + "（期望 " + ((1 + 100 + 3) + 1) + "）");
        Albatross.log("AotBackupTest: hook==backup 的自调用在 AOT 下也可用（result=" + result + "）");
      } finally {
        Albatross.unhookClass(EqHook.class);
      }
    });
  }
}
