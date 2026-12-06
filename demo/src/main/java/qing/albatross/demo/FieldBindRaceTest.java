package qing.albatross.demo;

import java.util.ArrayDeque;
import java.util.Random;

import qing.albatross.annotation.FieldRef;
import qing.albatross.annotation.MethodHookBackup;
import qing.albatross.annotation.StaticMethodHookBackup;
import qing.albatross.annotation.TargetClass;
import qing.albatross.core.Albatross;

/**
 * 回归：hook 装载/字段绑定窗口里对「可移动 GC 堆对象」的裸指针写。
 *
 * <p>背景（车队 system_server 崩溃根因，2026-10-12 定位）：framework 在 hookClass/字段绑定
 * 时要对 GC 会搬移的对象做一批 4 字节直写——{@code SetObjectClass()} 是
 * {@code super_class_.Set(this,0)}（写常量 0）、{@code SetToFix/SetSkipCheck/markHooked} 是
 * access_flags 整字 RMW、{@code ArtField::Clone}/{@code jField->SetClass/SetArtFieldIndex}
 * 写 Field 镜像对象。这些写落在 {@code ObjectAccess::Decode} 解码出的<b>裸指针</b>上，解码与
 * 写之间隔着 JNI 调用（{@code ensureMethodClassInit} 里 {@code CallStaticBooleanMethod}
 * 之后才写同一个裸 clz，窗口最宽），且不在事务提交的停世界段内。ART 的并发复制 GC（分代
 * CC）在 kNative 线程持裸指针期间随时可能搬移对象、释放并复用其 region —— 旧地址上的写
 * 就落进后来的无关对象，表现为 HeapTaskDaemon 的
 * {@code 'klass pointer for ref: ... found to be null.'}（头部 4 字节被清零）或 GC 沿
 * 乱码引用 SEGV。真机现场：开机后 1~8 分钟（fleet setup 装插件的窗口），
 * 41 台里 8 起 system_server GC 崩溃。
 *
 * <p>用例把窗口反复打出来：bind/unbind 风暴（每次 hookClass/unhookClass 都重放全部裸指针写）
 * + 并发分配搅动线程逼出高频 young-gen CC 翻转；风暴结束后再主动 GC 扫描一遍，让落进
 * 已复用内存的写被标记阶段抓到。失败形态 = <b>原生崩</b>（GC abort/SEGV，无 Java 异常），
 * 或风暴后的完整性断言失败；修复（写前停世界/句柄化重解码）后跑完不崩。
 *
 * <p>档位：默认快档约 6s/用例；{@code ALBATROSS_STRESS=full} 取长浸泡档。
 */
public class FieldBindRaceTest {

  private static final boolean FULL = "full".equals(System.getenv("ALBATROSS_STRESS"));

  /** 对照开关：ALBATROSS_RACE_NO_CHURN=1 时关掉分配搅动线程（判别 GC 竞态 vs 重绑状态损坏）。 */
  private static final boolean NO_CHURN = "1".equals(System.getenv("ALBATROSS_RACE_NO_CHURN"));

  static volatile boolean running = true;
  static volatile Throwable churnError;

  /** 靶子：静态字段 + 实例字段 + 静态方法 + 实例方法，全走绑定路径。 */
  static class T {
    static String sName = "s-keep";
    int iVal = 7;

    static int touchStatic() {
      return 4242;
    }

    int get() {
      return iVal + 1;
    }
  }

  @TargetClass(T.class)
  static class TH {
    @FieldRef
    static String sName;
    @FieldRef
    int iVal;

    @StaticMethodHookBackup
    static int touchStatic() {
      return touchStatic();
    }

    @MethodHookBackup
    int get() {
      return get();
    }
  }

  /** 只有字段绑定的镜像（把字段写与方法 hook 写分开归因）。 */
  @TargetClass(T.class)
  static class THF {
    @FieldRef
    static String sName;
    @FieldRef
    int iVal;
  }

  public static void test() {
    TestRunner.run("fieldBindStorm", FieldBindRaceTest::fieldBindStorm);
    TestRunner.run("hookBindStorm", FieldBindRaceTest::hookBindStorm);
    TestRunner.run("postStormIntegrity", FieldBindRaceTest::postStormIntegrity);
  }

  /** 分配搅动 + 周期性显式 GC，让 young-gen CC 持续翻转。NO_CHURN 时返回 null（对照组）。 */
  static Thread startChurn(String name) {
    if (NO_CHURN)
      return null;
    Thread t = new Thread(() -> {
      Random r = new Random(name.hashCode());
      ArrayDeque<byte[]> keep = new ArrayDeque<>();
      try {
        while (running) {
          keep.add(new byte[r.nextInt(96 * 1024) + 1024]);
          if (keep.size() > 3072)
            keep.pollFirst();
          if (r.nextInt(96) == 0)
            System.gc();
        }
      } catch (Throwable e) {
        churnError = e;
      }
    }, name);
    t.setDaemon(true);
    t.start();
    return t;
  }

  static long stormMs() {
    return FULL ? 60_000 : 6_000;
  }

  static void fieldBindStorm() {
    if (!Albatross.isFieldEnable())
      throw TestRunner.skip("字段 hook 未启用（FLAG_FIELD_INVALID）");
    running = true;
    churnError = null;
    Thread churn = startChurn("fieldBindChurn");
    long deadline = System.currentTimeMillis() + stormMs();
    int ok = 0, fail = 0;
    try {
      while (System.currentTimeMillis() < deadline) {
        try {
          // 每次 hookClass 都重放：markHooked(RMW)、SetObjectClass(写0)、Clone/SetClass/
          // SetArtFieldIndex(Field 对象写)、SetSkipCheck；unhookClass 再来一遍恢复写。
          if (Albatross.hookClass(THF.class, T.class) > 0)
            ok++;
          else
            fail++;
          Albatross.unhookClass(THF.class, T.class);
        } catch (Throwable ignore) {
          fail++;
        }
      }
    } finally {
      running = false;
      joinQuiet(churn);
    }
    if (churnError != null)
      throw new AssertionError("churn 线程异常", churnError);
    Albatross.log("fieldBindStorm ok=" + ok + " fail=" + fail);
  }

  static void hookBindStorm() {
    if (!Albatross.isFieldEnable())
      throw TestRunner.skip("字段 hook 未启用（FLAG_FIELD_INVALID）");
    running = true;
    churnError = null;
    Thread churn = startChurn("hookBindChurn");
    long deadline = System.currentTimeMillis() + stormMs();
    int ok = 0, fail = 0;
    try {
      while (System.currentTimeMillis() < deadline) {
        try {
          // 静态方法 hook 会走 ensureMethodClassInit（JNI 调用后才写裸 clz，最宽窗口）；
          // 实例方法 hook 走 SetObjectClass 的 4 字节清零写。
          if (Albatross.hookClass(TH.class, T.class) > 0)
            ok++;
          else
            fail++;
          T.sName.length();
          new T().get();
          Albatross.unhookClass(TH.class, T.class);
        } catch (Throwable ignore) {
          fail++;
        }
      }
    } finally {
      running = false;
      joinQuiet(churn);
    }
    if (churnError != null)
      throw new AssertionError("churn 线程异常", churnError);
    Albatross.log("hookBindStorm ok=" + ok + " fail=" + fail);
  }

  /** 风暴后完整性：主动 GC 多轮把标记阶段跑一遍（撞已落进复用内存的写），再验字段值与读写。 */
  static void postStormIntegrity() {
    for (int i = 0; i < 8; i++) {
      byte[][] junk = new byte[512][];
      for (int j = 0; j < junk.length; j++)
        junk[j] = new byte[8192];
      System.gc();
    }
    assert "s-keep".equals(T.sName) : "静态字段被污染: " + T.sName;
    T t = new T();
    assert t.get() == 8 : "实例方法被污染: " + t.get();
    assert T.touchStatic() == 4242 : "静态方法被污染";
    if (Albatross.isFieldEnable()) {
      try {
        assert Albatross.hookClass(THF.class, T.class) > 0 : "风暴后字段绑定失效";
        // 实例字段不走 A17 的"解析时冻结静态缓存"路径，重绑后的读写校验跨版本成立
        T ti = new T();
        ti.iVal = 321;
        THF thf = Albatross.convert(ti, THF.class);
        assert thf.iVal == 321 : "绑定后实例字段读错位: " + thf.iVal;
        thf.iVal = 654;
        assert ti.iVal == 654 : "绑定后实例字段写错位: " + ti.iVal;
        // 静态字段重绑读写依赖线程缓存失效，A17(36+) 已知走"解析时冻结缓存对"，不校验
        if (android.os.Build.VERSION.SDK_INT < 36) {
          THF.sName = "after";
          assert "after".equals(T.sName) : "绑定后静态字段读写错位";
        }
        Albatross.unhookClass(THF.class, T.class);
      } catch (Throwable e) {
        throw new AssertionError("风暴后 hookClass 异常: " + e, e);
      }
    }
  }

  static void joinQuiet(Thread t) {
    if (t == null)
      return;
    try {
      t.join(3_000);
    } catch (InterruptedException ignore) {
    }
  }
}
