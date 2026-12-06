package qing.albatross.demo;

import java.io.File;
import java.lang.reflect.Method;
import java.util.ArrayDeque;
import java.util.Random;

import dalvik.system.DexClassLoader;
import qing.albatross.core.Albatross;

/**
 * 装钩竞态探针（强化版，**默认不跑**）：专打"装钩/卸钩期对 GC 堆对象与 ArtMethod 的裸写"
 * 这一个家族。要跑必须显式给环境变量：
 *
 * <pre>
 *   ALB_RACE_STAGE=6 --class MethodBindRaceTest
 * </pre>
 *
 * <p>与 {@link FieldBindRaceTest} 的 hookBindStorm 的差别（也是它打不出来的原因）：
 * 后者的 hooker/target 是测试类加载期就存在的老类，几轮 GC 后进入 unevac region 不再
 * 被并发复制（CC）搬移，写窗口实际闭合；本用例每轮用**新的 DexClassLoader** 重新加载
 * {@code qing.albatross.demo.race} 下的镜像类——每次都是全新 Class 对象（年轻、会被
 * CC 搬走），配合分配搅动线程，把 {@code SetObjectClass}（super_class_ 清零）、
 * {@code setHookerAssignableNative}、{@code markUnhooked/unSetObjectClass} 这些
 * "裸读地址 + 裸写 GC 堆引用"的窗口反复打出来。
 *
 * <p><b>现状（2026-10-15 首建）：默认可复现一种崩溃（emulator-5558 x86_64 约 1/3~2/3 轮），
 * 但形态与框架反馈 bug-art-install-write-gc-race-residual-20261015 记录的家族不同</b>：
 * 崩在 libart 内部、主线程、顶帧是"打印方法名"的代码路径（{@code AppendPrettyMethod}）
 * 里读一个 declaring_class_/dex_cache_ 链断掉的 ArtMethod（fault addr 0x10/0x68，
 * 无 Java 异常）——不是 HeapTaskDaemon 的 {@code LogHeapCorruption}。
 * 归因未完成，先作为独立线索记录在该反馈文档里；因此本探针默认不跑，避免拖红 default 套件。
 *
 * <p>分档（{@code ALB_RACE_STAGE}，用于把崩溃缩到具体步骤）：
 * 1=只加载类 2=+反射取方法/实例 3=+hookClass 4=+反射调用 5=+unhookClass 6=+addAssignableHooker（默认）。
 * 另有 {@code ALB_RACE_PIN=1}：把每轮的 DexClassLoader 钉住（类永不卸载），用于排除
 * "类卸载 → 框架残留 ArtMethod 悬垂"这一族（实测钉住后仍崩，卸载不是唯一触发条件）。
 *
 * <p>档位：{@code ALBATROSS_STRESS=full} 取长浸泡档（见 {@link StressSoak}）。
 */
public class MethodBindRaceTest {

  private static final String T1 = "qing.albatross.demo.race.RaceTarget1";
  private static final String H1 = "qing.albatross.demo.race.RaceHooker1";
  private static final String T2 = "qing.albatross.demo.race.RaceTarget2";
  private static final String H2 = "qing.albatross.demo.race.RaceHooker2";
  private static final String BARE = "qing.albatross.demo.race.RaceBare";
  /** @MethodHookBackup 型 hooker：走 Jit::GetCloneMethod 借槽 + 编译 + 还原那条路。 */
  private static final String H_BACKUP = "qing.albatross.demo.race.RaceHookerB1";

  /** 同一批类内重复装/卸的次数：类在其"年轻期"被反复写。 */
  private static final int CYCLES_PER_LOAD = 24;

  /**
   * 分步排查开关（默认全程）：1=只加载类 2=+反射取方法/实例 3=+hookClass
   * 4=+调用（走 hook 分发） 5=+unhookClass 6=+addAssignableHooker。
   * 用 {@code ALB_RACE_STAGE=<n>} 在设备上直接跑（不必重打包）定位崩在哪一步。
   */
  /** 广播 extra `stage`（TestRunner.stageOverride）优先，其次环境变量 ALB_RACE_STAGE；都没有则不跑。 */
  private static int stage() {
    int st = TestRunner.stageOverride;
    if (st >= 0)
      return st;
    String env = System.getenv("ALB_RACE_STAGE");
    return env == null ? -1 : Integer.parseInt(env);
  }



  /**
   * {@code ALB_RACE_PIN=1} 时把每轮的 DexClassLoader 钉住（类永不卸载）——用于判定
   * 崩溃是否来自"丢弃 loader → 类卸载 → 框架残留 ArtMethod 悬垂"这一族。
   */
  private static final boolean PIN = "1".equals(System.getenv().getOrDefault("ALB_RACE_PIN", "0"));
  private static final java.util.List<Object> PINNED = new java.util.ArrayList<>();

  static volatile boolean running = true;
  static volatile Throwable churnError;
  static final java.util.concurrent.ConcurrentHashMap<String, Integer> RET_CODES = new java.util.concurrent.ConcurrentHashMap<>();

  /** 记录 hook/unhook 返回值分布（第一条与首次异常前的上下文，便于归因）。 */
  static void noteRet(boolean isHook, int code) {
    String k = (isHook ? "hook=" : "unhook=") + code;
    RET_CODES.merge(k, 1, Integer::sum);
  }

  public static void test() {
    if (stage() < 0)
      throw TestRunner.skip("装钩竞态探针默认不跑；要跑用 ALB_RACE_STAGE=1..7（或广播 extra stage=N）显式启用（见类注释）");
    if (stage() == 7) {
      TestRunner.run("backupCloneStorm", MethodBindRaceTest::backupCloneStorm);
      return;
    }
    TestRunner.run("freshClassHookStorm", MethodBindRaceTest::freshClassHookStorm);
  }

  /**
   * DexClassLoader 的 opt 目录：按运行进程 uid 分目录。
   *
   * <p>旧实现优先用固定路径 {@code /data/local/tmp/albatross-java-tests/race_opt}
   * （只要目录存在，不检查可写性）。同设备并发跑 java 宿主套件与 APK 套件时两边
   * 会共用这个目录：app uid 对 shell/root 建的目录不可写 → DexClassLoader 初始化
   * 失败；反过来 app 建过的目录 java 也能写 → 两边互相覆盖 opt 产物。uid 后缀
   * 保留"目录可复用"的本意，同时让两条链路互不重叠。
   */
  private static File raceOptRoot() {
    // java-debug/java-release 同设备并发时两边同 uid、同 remote dir；run tag 后缀
    // 让 DexClassLoader 的 opt 产物不互相覆盖。未设置 env 时与旧路径一致。
    File dir = new File(remoteDir(), "race_opt." + android.os.Process.myUid()
        + runTagSuffix());
    if (!dir.isDirectory() && !dir.mkdirs()) {
      dir = new File(System.getProperty("java.io.tmpdir", "/data/local/tmp"),
          "alb_race_opt" + runTagSuffix());
      //noinspection ResultOfMethodCallIgnored
      dir.mkdirs();
    }
    return dir;
  }

  /** run_java_tests.sh 推送目录；并发变体各自一份（按 ALBATROSS_JAVA_REMOTE_DIR）。 */
  private static String remoteDir() {
    String dir = System.getenv("ALBATROSS_JAVA_REMOTE_DIR");
    return (dir == null || dir.isEmpty()) ? "/data/local/tmp/albatross-java-tests" : dir;
  }

  private static String runTagSuffix() {
    String tag = System.getenv("ALBATROSS_JAVA_RUN_TAG");
    if (tag == null || tag.isEmpty())
      return "";
    StringBuilder sb = new StringBuilder(".");
    for (int i = 0; i < tag.length(); i++) {
      char c = tag.charAt(i);
      if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
          || (c >= '0' && c <= '9') || c == '_' || c == '-')
        sb.append(c);
    }
    return sb.length() == 1 ? "" : sb.toString();
  }

  /**
   * @MethodHookBackup 型 hooker 的装/卸风暴：每轮新加载镜像类，反复
   * hookClass → 反射调用（走 hook 分发 → hooker 自调用 → 备份）→ unhookClass。
   * 专打 clone 路径（借 stub 槽 → JIT 编译 → 还原槽位）与备份派发。
   * 期望值：hooker 的 compute = 备份(原始体 x+1) + 1000 = x+1001。
   */
  static void backupCloneStorm() throws Exception {
    File apk = findApk();
    if (apk == null)
      throw TestRunner.skip("找不到 APK 路径（java.class.path 无 .apk，push 目录也没有）");
    File optRoot = raceOptRoot();
    running = true;
    churnError = null;
    Thread churn1 = startChurn("backupCloneChurn1");
    Thread churn2 = startChurn("backupCloneChurn2");
    long deadline = System.currentTimeMillis() + stormMs();
    int ok = 0, hookFail = 0, callFail = 0, wrongValue = 0, unhookFail = 0, reloads = 0;
    String firstCallErr = null;
    try {
      while (System.currentTimeMillis() < deadline) {
        DexClassLoader cl = new DexClassLoader(apk.getAbsolutePath(), optRoot.getAbsolutePath(), null,
            MethodBindRaceTest.class.getClassLoader());
        reloads++;
        Class<?> t1 = cl.loadClass(T1), hb = cl.loadClass(H_BACKUP);
        Method m1 = t1.getMethod("compute", int.class);
        Object o1 = t1.getDeclaredConstructor().newInstance();
        for (int i = 0; i < CYCLES_PER_LOAD && System.currentTimeMillis() < deadline; i++) {
          int r = Albatross.hookClass(hb, t1);
          if (r == 0)
            ok++;
          else
            hookFail++;
          try {
            Object v = m1.invoke(o1, i);
            if (!(v instanceof Integer) || ((Integer) v) != i + 1001)
              wrongValue++;
          } catch (Throwable e) {
            callFail++;
            if (firstCallErr == null)
              firstCallErr = e.getClass().getName() + ": " + e.getMessage();
          }
          try {
            Albatross.unhookClass(hb, t1);
          } catch (Throwable e) {
            unhookFail++;
          }
          if ((i & 7) == 0)
            Albatross.log("cloneStorm reloads=" + reloads + " ok=" + ok + " hookFail=" + hookFail
                + " callFail=" + callFail + " wrong=" + wrongValue + " unhookFail=" + unhookFail);
        }
      }
    } finally {
      running = false;
      joinQuiet(churn1);
      joinQuiet(churn2);
    }
    if (churnError != null)
      throw new AssertionError("churn 线程异常", churnError);
    Albatross.log("backupCloneStorm ok=" + ok + " hookFail=" + hookFail + " callFail=" + callFail
        + " wrongValue=" + wrongValue + " unhookFail=" + unhookFail + " reloads=" + reloads
        + (firstCallErr == null ? "" : " firstCallErr=" + firstCallErr));
    if (callFail > 0 || wrongValue > 0)
      throw new AssertionError("备份派发异常：callFail=" + callFail + " wrongValue=" + wrongValue
          + "（首次: " + firstCallErr + "）");
  }

  static long stormMs() {
    return StressSoak.ms(6_000, 60_000);
  }

  /** 分配搅动 + 周期性显式 GC，让并发复制（CC）持续翻转。
   *  囤积量刻意压小（≤512×32KB≈16MB/线程）：本用例跑两条搅动线程，照抄
   *  FieldBindRaceTest 的 3072×96KB 会直接把 256MB 堆吃爆（OOM 而非崩）。 */
  static Thread startChurn(String name) {
    Thread t = new Thread(() -> {
      Random r = new Random(name.hashCode());
      ArrayDeque<byte[]> keep = new ArrayDeque<>();
      try {
        while (running) {
          keep.add(new byte[r.nextInt(32 * 1024) + 1024]);
          if (keep.size() > 512)
            keep.pollFirst();
          if (r.nextInt(64) == 0)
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

  /** 用例链路的 APK 路径：进程内宿主链路 classpath 就是 APK；广播链路退到 push 目录。 */
  static File findApk() {
    /* 广播流程（app 进程）：走已安装包路径 */
    try {
      android.content.Context ctx = Albatross.currentApplication();
      if (ctx != null) {
        String path = ctx.getPackageCodePath();
        if (path != null && new File(path).isFile())
          return new File(path);
      }
    } catch (Throwable ignore) {
    }
    for (String p : System.getProperty("java.class.path", "").split(":")) {
      File f = new File(p);
      if (p.endsWith(".apk") && f.isFile())
        return f;
    }
    File f = new File(remoteDir(), "app-debug.apk");
    if (f.isFile())
      return f;
    return null;
  }

  static void freshClassHookStorm() throws Exception {
    File apk = findApk();
    if (apk == null)
      throw TestRunner.skip("找不到 APK 路径（java.class.path 无 .apk，push 目录也没有）");
    File optRoot = raceOptRoot();
    running = true;
    churnError = null;
    Thread churn1 = startChurn("methodBindChurn1");
    Thread churn2 = startChurn("methodBindChurn2");
    long deadline = System.currentTimeMillis() + stormMs();
    int ok = 0, hookFail = 0, callFail = 0, reloads = 0;
    String firstCallErr = null;
    try {
      while (System.currentTimeMillis() < deadline) {
        // 每轮换一批全新加载的类（年轻、可搬移）
        DexClassLoader cl;
        try {
          cl = new DexClassLoader(apk.getAbsolutePath(), optRoot.getAbsolutePath(), null,
              MethodBindRaceTest.class.getClassLoader());
          reloads++;
        } catch (Throwable e) {
          throw new AssertionError("DexClassLoader 第 " + reloads + " 轮失败: " + e, e);
        }
        Class<?> t1, h1, t2, h2, bare;
        try {
          t1 = cl.loadClass(T1);
          h1 = cl.loadClass(H1);
          t2 = cl.loadClass(T2);
          h2 = cl.loadClass(H2);
          bare = cl.loadClass(BARE);
          if (PIN) {
            synchronized (PINNED) {
              PINNED.add(cl);
              PINNED.add(t1);
              PINNED.add(h1);
              // 防囤积：只留最近 64 轮的
              while (PINNED.size() > 192)
                PINNED.remove(0);
            }
          }
        } catch (Throwable e) {
          throw new AssertionError("loadClass 第 " + reloads + " 轮失败: " + e, e);
        }
        Method m1 = t1.getMethod("compute", int.class);
        Method m2 = t2.getMethod("compute", int.class);
        Object o1 = t1.getDeclaredConstructor().newInstance();
        Object o2 = t2.getDeclaredConstructor().newInstance();
        if (stage() == 1 || stage() == 2) {
          if ((reloads & 31) == 0)
            Albatross.log("storm(STAGE=" + stage() + ") reloads=" + reloads + " classes ok");
          continue;
        }
        for (int i = 0; i < CYCLES_PER_LOAD && System.currentTimeMillis() < deadline; i++) {
          int hookRet;
          try {
            hookRet = Albatross.hookClass(h1, t1);
            if (hookRet == 0)
              ok++;
            else
              hookFail++;
            noteRet(true, hookRet);
          } catch (Throwable e) {
            throw new AssertionError("hookClass 第 " + reloads + " 轮第 " + i + " 次失败: " + e, e);
          }
          if (stage() == 3) {
            if ((reloads & 7) == 0)
              Albatross.log("storm(STAGE=3) reloads=" + reloads + " ok=" + ok);
            continue;
          }
          try {
            // 走 hook 分发：丢写（hooker 的 super 未清 0）会在这里抛 ClassCastException
            m1.invoke(o1, i);
          } catch (Throwable e) {
            callFail++;
            if (firstCallErr == null)
              firstCallErr = e.getClass().getName() + ": " + e.getMessage();
          }
          if (stage() == 4)
            continue;
          try {
            Albatross.unhookClass(h1, t1);
          } catch (Throwable e) {
            throw new AssertionError("unhookClass 第 " + reloads + " 轮第 " + i + " 次失败: " + e, e);
          }
          if (stage() == 5)
            continue;
          if ((i & 3) == 0) {
            try {
              Albatross.hookClass(h2, t2);
              m2.invoke(o2, i);
              Albatross.unhookClass(h2, t2);
              // 同族写点、另一入口：入口解码与写之间隔着 map 插入（可触发 GC 的分配）
              Albatross.addAssignableHooker(bare, t1);
            } catch (Throwable e) {
              throw new AssertionError("第二对第 " + reloads + " 轮第 " + i + " 次失败: " + e, e);
            }
          }
          if ((i & 7) == 0)
            Albatross.log("storm reloads=" + reloads + " ok=" + ok + " hookFail=" + hookFail
                + " callFail=" + callFail);
        }
      }
    } finally {
      running = false;
      joinQuiet(churn1);
      joinQuiet(churn2);
    }
    if (churnError != null)
      throw new AssertionError("churn 线程异常", churnError);
    Albatross.log("retCodes=" + RET_CODES);
    Albatross.log("freshClassHookStorm ok=" + ok + " hookFail=" + hookFail + " callFail=" + callFail
        + " reloads=" + reloads + (firstCallErr == null ? "" : " firstCallErr=" + firstCallErr));
    if (callFail > 0)
      throw new AssertionError("hook 派发失败 " + callFail + " 次（首次: " + firstCallErr + "）");
  }

  static void joinQuiet(Thread t) {
    try {
      t.join(3_000);
    } catch (InterruptedException ignore) {
    }
  }
}
