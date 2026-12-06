package qing.albatross.demo;

import android.os.Build;

import java.lang.reflect.Method;

import qing.albatross.annotation.FieldRef;
import qing.albatross.annotation.TargetClass;
import qing.albatross.core.Albatross;

/**
 * 回归：镜像（{@code @FieldRef}）写目标 <b>final</b> 字段必须成功、且落到真实字段，
 * 任何版本都不得抛 {@code IllegalAccessError}。
 * 背景
 *
 * <p>写点必须放在「装钩之后才第一次初始化」的独立类里。ART 在类初始化时验证方法，
 * final 字段的写检查只在「写点所在类未被验证 / 验证时该字段已是 final」时触发；
 * 若写点所在类在装钩前就验证过（kAccSkipAccessChecks 已置位），检查被整段跳过 ——
 * 这正是同一份代码 A13 抛错、A14 静默生效的来源，也让老用例测不出问题。
 * 因此这里的 Writer/StaticWriter 只允许从 test() 里、hookClass 之后调用。
 */
public class FinalFieldWriteTest {

  static final int INT_SENTINEL = 0x5EED;
  static final String STR_SENTINEL = "SENTINEL-PKG";
  static final long LONG_SENTINEL = 0x5EEDL;

  static class Target {
    /* 初始值一律用非常量表达式：javac 会把「final + 常量表达式」的字段当 constant variable
     * 在引用点内联成字面量（实例 final 也一样，JLS 13.1），那样断言读的是编译期常量、
     * 根本碰不到字段，测不出写入是否落地。非常量初始化才会发射 getstatic/getfield。 */
    static final long STATIC_FINAL = Long.parseLong("400");
    final int intFinal = Integer.parseInt("41");
    final String strFinal = String.valueOf("origin");
  }

  @TargetClass(Target.class)
  static class TargetH {
    @FieldRef
    int intFinal;
    @FieldRef
    String strFinal;
  }

  @TargetClass(Target.class)
  static class TargetStaticH {
    @FieldRef
    static long STATIC_FINAL;
  }

  /** 装钩后第一次初始化：验证期的 final 写检查在这里才会撞上被改写成 final 的镜像字段。 */
  static class Writer {
    static void write(Target target) {
      TargetH h = Albatross.convert(target, TargetH.class);
      h.intFinal = INT_SENTINEL;
      h.strFinal = STR_SENTINEL;
    }
  }

  /** 静态字段单独一个写点类，避免实例用例先把它验证掉后静态用例失去区分力。 */
  static class StaticWriter {
    static void write() {
      TargetStaticH.STATIC_FINAL = LONG_SENTINEL;
    }
  }

  /** JIT 路径：编译发生在装钩之后，编译器按当前（已清 final 的）ArtField 内联写。 */
  static class JitWriter {
    static void write(Target target) {
      TargetH h = Albatross.convert(target, TargetH.class);
      h.intFinal = INT_SENTINEL;
    }
  }

  public static void test() {
    Albatross.log("FinalFieldWriteTest start");
    if (!Albatross.isFieldEnable())
      throw TestRunner.skip("字段 hook 未启用(FLAG_FIELD_INVALID)");

    TestRunner.run("write-final-instance-field", () -> {
      Target target = new Target();
      int hooked = Albatross.hookClass(TargetH.class);
      if (hooked != 2)
        throw new AssertionError("hookClass(TargetH)=" + hooked + ", expect 2");
      Writer.write(target);
      if (target.intFinal != INT_SENTINEL)
        throw new AssertionError("target.intFinal=" + target.intFinal + ", expect " + INT_SENTINEL);
      if (!STR_SENTINEL.equals(target.strFinal))
        throw new AssertionError("target.strFinal=" + target.strFinal);
      TargetH mirror = Albatross.convert(target, TargetH.class);
      if (mirror.intFinal != INT_SENTINEL || !STR_SENTINEL.equals(mirror.strFinal))
        throw new AssertionError("mirror read back: " + mirror.intFinal + "/" + mirror.strFinal);
    });

    TestRunner.run("write-final-instance-field-jit", () -> {
      Method write = JitWriter.class.getDeclaredMethod("write", Target.class);
      Class.forName(JitWriter.class.getName(), true, JitWriter.class.getClassLoader());
      if (!Albatross.compileMethod(write)) {
        /* 显式编译不可用（方法带 kAccCompileDontBother 等）时退回热点计数，让 ART 自己编；
         * 上限 10 万次调用，仍编不上就 skip（-Xint 宿主不会编）。 */
        Target warm = new Target();
        for (int i = 0; i < 100000
            && Albatross.getMethodEntryKind(write) != Albatross.ENTRY_JIT; i++)
          JitWriter.write(warm);
        if (Albatross.getMethodEntryKind(write) != Albatross.ENTRY_JIT)
          throw TestRunner.skip("JIT 没编上该写点（-Xint 宿主？）: entryKind="
              + Albatross.getMethodEntryKind(write) + ", compileMethod=false");
      }
      Target target = new Target();
      JitWriter.write(target);
      if (target.intFinal != INT_SENTINEL)
        throw new AssertionError("target.intFinal=" + target.intFinal + ", expect " + INT_SENTINEL);
    });

    if (Build.VERSION.SDK_INT >= 37) {
      /* >=37 的静态字段走 Java 反射绑定（Albatross.backupField），不重指 ArtField，
       * 镜像写不承诺落到目标字段，这里不测。 */
      TestRunner.run("write-final-static-field", () -> {
        throw TestRunner.skip("SDK " + Build.VERSION.SDK_INT + " 静态字段走反射绑定，不测镜像写");
      });
    } else {
      TestRunner.run("write-final-static-field", () -> {
        if (!Albatross.containsFlags(Albatross.FLAG_FIELD_BACKUP_STATIC))
          throw TestRunner.skip("静态字段备份不可用(FLAG_FIELD_BACKUP_STATIC 未置位)");
        if (Target.STATIC_FINAL != 400L)
          throw new AssertionError("static baseline=" + Target.STATIC_FINAL + ", expect 400");
        int hooked = Albatross.hookClass(TargetStaticH.class);
        if (hooked != 1)
          throw new AssertionError("hookClass(TargetStaticH)=" + hooked + ", expect 1");
        StaticWriter.write();
        if (Target.STATIC_FINAL != LONG_SENTINEL)
          throw new AssertionError("Target.STATIC_FINAL=" + Target.STATIC_FINAL
              + ", expect " + LONG_SENTINEL);
      });
    }

    Albatross.log("FinalFieldWriteTest end");
  }
}
