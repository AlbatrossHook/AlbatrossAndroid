package qing.albatross.demo;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Method;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.Adler32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import qing.albatross.annotation.MethodBackup;
import qing.albatross.annotation.MethodHook;
import qing.albatross.annotation.StaticMethodBackup;
import qing.albatross.annotation.TargetClass;
import qing.albatross.core.Albatross;

/**
 * {@code @TargetClass(pendingHook = true)} 的回归用例：**目标类所在的 dex 在装钩时还没加载**。
 *
 * <p>机制：装钩时目标类在任何已登记的 ClassLoader 里都找不到 → {@code hookClass} 只把类名
 * 登记进 pending 表（返回 0，方法上还没有 hook）；之后 app 加载了带这个类的 dex、类被
 * 初始化时，ART 的 {@code ClassLinker::InitializeClass} 返回点（Android 15+ 的主力；≤14
 * 另有一条 FixupStaticTrampolines 路径）触发 native {@code classInitCallback} → Java
 * {@code onClassInit} 再走一遍 hookClass，把方法 hook 补上。两条触发点可能先后/并发进来
 * （等待初始化的线程也会从 InitializeClass 返回 true），native 侧原子摘登记、Java 侧再
 * claim 一次，保证同一个方法只装一遍。
 *
 * <p>怎么在 demo 里造出"还没加载的 dex"：demo 的类都在自己的 APK 里、任何已知 loader 都
 * 能加载到，所以用例在运行时复制 APK 里定义目标类的那个 dex，把类描述符**等长**改名
 * （{@code LateDexTargetA} → {@code LateDexTargetB}）后重算 dex 的 SHA-1 / Adler32，
 * 再用 {@link dalvik.system.DexClassLoader} 加载——对原 APK 的类路径来说，改名后的类就是
 * "dex 还没加载"的那个类，和插件/动态 dex 的真实场景一致。
 *
 * <p>用例：
 * <ol>
 *   <li>lateDexClassInit —— 登记 pending（重复登记返回 CLASS_ALREADY_HOOK）→ 加载改名 dex
 *       → 两个线程并发首次初始化 → 只装一遍 hook → 强制可见化后仍只有 1 个 hook →
 *       首次调用命中 hook，backup 拿到原值。</li>
 *   <li>alreadyLoadedTarget —— 目标类已初始化时 pendingHook 退化成普通装钩（立即生效）。</li>
 *   <li>unhookBeforeDexLoaded —— dex 还没加载就 unhook：必须取消登记，之后该 dex 加载、
 *       类初始化都不能把 hook 装回去。</li>
 *   <li>unhookAfterLateInstall —— 装钩发生在目标类"可见化之前"，装完再 unhook：必须恢复
 *       原实现，之后强制可见化（≤14 会跑 Fixup）也不能把 hook 复活。</li>
 *   <li>instanceMethodPending —— pending 目标是实例方法（不走 resolution stub/toFix 分支）。</li>
 *   <li>clinitFailure —— 目标类 {@code <clinit>} 抛异常：不能装钩、不能崩；该类不会再初始化，
 *       登记也不会再有回调（用例只断言这两点）。</li>
 * </ol>
 *
 * <p>同进程重跑（矩阵类级重试/广播重跑）时上一轮装过的 hooker 还带着"已 hook"标记、
 * pending 路径无法再构造，相关用例按 SKIP 上报（不算失败）。
 */
public class PendingHookTest {

  /** 原 APK 里的类（用例不直接引用它，只在 dex 里被改名后加载）。 */
  public static class LateDexTargetA {
    public static String value(String s) {
      return "dex-orig:" + s;
    }
  }

  public static class LateDexTargetC {
    public static String value(String s) {
      return "dex2-orig:" + s;
    }
  }

  /** 装钩后、可见化之前 unhook 的目标（静态方法）。 */
  public static class LateDexTargetE {
    public static String value(String s) {
      return "dex4-orig:" + s;
    }
  }

  /** 实例方法目标：pending 装钩不走 resolution stub/toFix 那条分支。 */
  public static class LateDexTargetG {
    public String value(String s) {
      return "dex6-orig:" + s;
    }
  }

  /** {@code <clinit>} 必失败的目标：InitializeClass 返回 false，回调不应触发。 */
  public static class LateDexTargetI {
    static {
      /* 用运行期条件让 javac 认为块能正常结束，实际一定抛。 */
      if (System.currentTimeMillis() >= 0)
        throw new RuntimeException("clinit-boom");
    }

    public static String value(String s) {
      return "dex5-orig:" + s;
    }
  }

  public static class WarmTarget {
    public static int number() {
      return 7;
    }
  }

  private static final String DESC_A = "Lqing/albatross/demo/PendingHookTest$LateDexTargetA;";
  private static final String DESC_C = "Lqing/albatross/demo/PendingHookTest$LateDexTargetC;";
  private static final String DESC_E = "Lqing/albatross/demo/PendingHookTest$LateDexTargetE;";
  private static final String DESC_G = "Lqing/albatross/demo/PendingHookTest$LateDexTargetG;";
  private static final String DESC_I = "Lqing/albatross/demo/PendingHookTest$LateDexTargetI;";
  /**
   * 改名后的描述符**不能写成源码字面量**：dex 的 string_ids 必须严格有序且不重复，若
   * "…LateDexTargetB;" 已经被别的字符串常量占住（javac 会把它编进 string 表），改名后
   * 在原位置插入同名串 = 破坏排序，ART 会静默丢弃整个 dex（DexPathList 为空）。
   * 运行时拼出来，保证补丁后的 dex 里这个名字是唯一的。
   */
  private static final String DESC_B = DESC_A.substring(0, DESC_A.length() - 2) + "B;";
  private static final String DESC_D = DESC_C.substring(0, DESC_C.length() - 2) + "D;";
  private static final String DESC_F = DESC_E.substring(0, DESC_E.length() - 2) + "F;";
  private static final String DESC_H = DESC_G.substring(0, DESC_G.length() - 2) + "H;";
  private static final String DESC_J = DESC_I.substring(0, DESC_I.length() - 2) + "J;";
  private static final String NAME_B = "qing.albatross.demo.PendingHookTest$LateDexTargetB";
  private static final String NAME_D = "qing.albatross.demo.PendingHookTest$LateDexTargetD";
  private static final String NAME_F = "qing.albatross.demo.PendingHookTest$LateDexTargetF";
  private static final String NAME_H = "qing.albatross.demo.PendingHookTest$LateDexTargetH";
  private static final String NAME_J = "qing.albatross.demo.PendingHookTest$LateDexTargetJ";

  static final AtomicInteger lateCalls = new AtomicInteger();
  static final AtomicInteger cancelCalls = new AtomicInteger();
  static final AtomicInteger warmCalls = new AtomicInteger();
  static final AtomicInteger afterInstallCalls = new AtomicInteger();
  static final AtomicInteger instanceCalls = new AtomicInteger();
  static final AtomicInteger clinitFailCalls = new AtomicInteger();

  /** 同进程重跑时改名类已经被上一轮的 loader 定义过，pending 路径无法再构造。 */
  private static boolean pendingCaseRan;
  /** {@code <clinit>} 失败的那条用例会在 native/Java 两侧留下登记（目标类不会再初始化）。 */
  private static boolean clinitFailureCaseRan;

  @TargetClass(className = NAME_B, pendingHook = true)
  public static class LateDexTargetHook {
    @StaticMethodBackup
    private static native String value$Backup(String s);

    @MethodHook(isStatic = true)
    public static String value$Hook(String s) {
      lateCalls.incrementAndGet();
      return "hook(" + value$Backup(s) + ")";
    }
  }

  @TargetClass(className = NAME_D, pendingHook = true)
  public static class CancelDexTargetHook {
    @StaticMethodBackup
    private static native String value$Backup(String s);

    @MethodHook(isStatic = true)
    public static String value$Hook(String s) {
      cancelCalls.incrementAndGet();
      return "hook2(" + value$Backup(s) + ")";
    }
  }

  @TargetClass(className = "qing.albatross.demo.PendingHookTest$WarmTarget", pendingHook = true)
  public static class WarmTargetHook {
    @StaticMethodBackup
    private static native int number$Backup();

    @MethodHook(isStatic = true)
    public static int number$Hook() {
      warmCalls.incrementAndGet();
      return number$Backup() * 10;
    }
  }

  @TargetClass(className = NAME_F, pendingHook = true)
  public static class AfterInstallDexTargetHook {
    @StaticMethodBackup
    private static native String value$Backup(String s);

    @MethodHook(isStatic = true)
    public static String value$Hook(String s) {
      afterInstallCalls.incrementAndGet();
      return "hook4(" + value$Backup(s) + ")";
    }
  }

  /** 镜像类的实例方法 hook（hooker 的 `this` 是目标实例，与 ActivityHook 的写法一致）。 */
  @TargetClass(className = NAME_H, pendingHook = true)
  public static class InstanceDexTargetHook {
    @MethodBackup
    private native String value$Backup(String s);

    @MethodHook
    public String value$Hook(String s) {
      instanceCalls.incrementAndGet();
      return "ihook(" + value$Backup(s) + ")";
    }
  }

  @TargetClass(className = NAME_J, pendingHook = true)
  public static class ClinitFailTargetHook {
    @StaticMethodBackup
    private static native String value$Backup(String s);

    @MethodHook(isStatic = true)
    public static String value$Hook(String s) {
      clinitFailCalls.incrementAndGet();
      return "hook5(" + value$Backup(s) + ")";
    }
  }

  public static void test() {
    TestRunner.run("lateDexClassInit", PendingHookTest::caseLateDexClassInit);
    TestRunner.run("alreadyLoadedTarget", PendingHookTest::caseAlreadyLoaded);
    TestRunner.run("unhookBeforeDexLoaded", PendingHookTest::caseUnhookBeforeDexLoaded);
    TestRunner.run("unhookAfterLateInstall", PendingHookTest::caseUnhookAfterLateInstall);
    TestRunner.run("instanceMethodPending", PendingHookTest::caseInstanceMethodPending);
    TestRunner.run("clinitFailure", PendingHookTest::caseClinitFailure);
  }

  /** 主用例：装钩时 dex 还没加载 → dex 加载 + 并发类初始化 → 只装一遍 hook → 首次调用命中。 */
  static void caseLateDexClassInit() throws Throwable {
    if (pendingCaseRan) {
      throw TestRunner.skip("同进程重跑：上一轮加载的 dex 已经定义过改名目标类，pending 路径无法构造");
    }
    pendingCaseRan = true;
    ClassLoader appLoader = PendingHookTest.class.getClassLoader();

    int r = Albatross.hookClass(LateDexTargetHook.class, appLoader, null, null);
    check(r == 0, "dex 还没加载时 hookClass 应只登记 pending 并返回 0，实际 " + r);
    check(Albatross.isHooked(LateDexTargetHook.class), "pending 登记后 hooker 应标记为已 hook");
    int dup = Albatross.hookClass(LateDexTargetHook.class, appLoader, null, null);
    check(dup == Albatross.CLASS_ALREADY_HOOK,
        "pending 期间重复 hookClass 应返回 CLASS_ALREADY_HOOK，实际 " + dup);
    check(isClassMissing(appLoader, NAME_B), "装钩时目标类不应存在于 APK 类路径");

    ClassLoader lateLoader = loadRenamedDex(appLoader, DESC_A, DESC_B, NAME_B);
    /* 并发首次初始化：一个线程跑 <clinit>，另一个线程在 WaitForInitializeClass 里等；
     * 初始化完成后两个 InitializeClass 都返回 true → 两条回调并发进来。只允许装一遍
     * （否则方法上 2 个 hook、一次调用进两次 hook 体）。 */
    final CountDownLatch start = new CountDownLatch(1);
    final Class<?>[] loaded = new Class<?>[2];
    final Throwable[] failures = new Throwable[2];
    Thread[] initThreads = new Thread[2];
    for (int i = 0; i < initThreads.length; i++) {
      final int idx = i;
      initThreads[i] = new Thread(() -> {
        try {
          start.await();
          loaded[idx] = Class.forName(NAME_B, true, lateLoader);
        } catch (Throwable t) {
          failures[idx] = t;
        }
      }, "pending-init-" + i);
      initThreads[i].start();
    }
    start.countDown();
    for (Thread t : initThreads)
      t.join(30_000);
    check(failures[0] == null && failures[1] == null,
        "并发 Class.forName 失败: " + failures[0] + " / " + failures[1]);
    check(loaded[0] != null && loaded[0] == loaded[1], "两个线程应拿到同一个 Class 实例");
    Class<?> lateClass = loaded[0];
    Method value = lateClass.getDeclaredMethod("value", String.class);
    check(awaitHookInstalled(value, 1),
        "dex 加载 + 类初始化后 pending hook 没装上（类初始化回调失效）");
    check(lateCalls.get() == 0, "装钩本身不应触发业务方法，实际 " + lateCalls.get() + " 次");
    /* 双触发去重：强制可见化（≤14 会执行 FixupStaticTrampolines 回调）后必须仍然只有 1 个 hook。 */
    Albatross.ensureClassInitialized(lateClass);
    int hookCount = Albatross.getMethodHookCount(value);
    check(hookCount == 1, "类可见化后 hook 被重复安装，hook 数 " + hookCount);

    Object hooked = value.invoke(null, "x");
    check("hook(dex-orig:x)".equals(hooked), "首次调用未命中 hook（或 backup 值不对）: " + hooked);
    check(lateCalls.get() == 1, "hook 应只调用一次（无递归/重复安装），实际 " + lateCalls.get());
  }

  /** 目标类已初始化：pendingHook 不应等待，装钩立即生效。 */
  static void caseAlreadyLoaded() throws Throwable {
    check(WarmTarget.number() == 7, "WarmTarget 原实现异常");
    int r = Albatross.hookClass(WarmTargetHook.class);
    check(r > 0, "目标类已加载时应立即装钩，实际返回 " + r);
    check(warmCalls.get() == 0, "装钩本身不应触发业务方法");
    int hooked = WarmTarget.number();   // 消息参数会提前求值，不能写在 check 的消息里
    check(hooked == 70, "hook 未生效: " + hooked);
    check(warmCalls.get() == 1, "hook 调用次数应为 1，实际 " + warmCalls.get());
    Albatross.unhookClass(WarmTargetHook.class);
    check(WarmTarget.number() == 7, "unhook 后应恢复原实现");
  }

  /** dex 还没加载就 unhook：要取消 pending 登记，之后类初始化不能把 hook 装回去。 */
  static void caseUnhookBeforeDexLoaded() throws Throwable {
    ClassLoader appLoader = PendingHookTest.class.getClassLoader();
    int r = Albatross.hookClass(CancelDexTargetHook.class, appLoader, null, null);
    check(r == 0, "dex 还没加载时 hookClass 应返回 0，实际 " + r);
    check(Albatross.isHooked(CancelDexTargetHook.class), "pending 登记后 hooker 应标记为已 hook");
    Albatross.unhookClass(CancelDexTargetHook.class, appLoader, null);
    check(!Albatross.isHooked(CancelDexTargetHook.class), "unhook 后 hooker 不应再标记为已 hook");

    ClassLoader lateLoader = loadRenamedDex(appLoader, DESC_C, DESC_D, NAME_D);
    Class<?> lateClass = Class.forName(NAME_D, true, lateLoader);
    Method value = lateClass.getDeclaredMethod("value", String.class);
    Object original = value.invoke(null, "z");
    check("dex2-orig:z".equals(original), "已取消的 pending hook 被装回去了: " + original);
    check(cancelCalls.get() == 0, "已取消的 hook 被调用 " + cancelCalls.get() + " 次");
    check(Albatross.getMethodHookCount(value) == 0,
        "已取消的 pending hook 仍被安装，hook 数 " + Albatross.getMethodHookCount(value));
  }

  /**
   * 装钩发生在目标类可见化之前（InitializeClass 返回点），装完立刻 unhook：必须恢复原实现；
   * 之后再强制可见化（≤14 会跑 FixupStaticTrampolines）也不能把 hook 复活或改错入口。
   */
  static void caseUnhookAfterLateInstall() throws Throwable {
    ClassLoader appLoader = PendingHookTest.class.getClassLoader();
    int r = Albatross.hookClass(AfterInstallDexTargetHook.class, appLoader, null, null);
    check(r == 0, "dex 还没加载时 hookClass 应返回 0，实际 " + r);

    ClassLoader lateLoader = loadRenamedDex(appLoader, DESC_E, DESC_F, NAME_F);
    Class<?> lateClass = Class.forName(NAME_F, true, lateLoader);
    Method value = lateClass.getDeclaredMethod("value", String.class);
    check(awaitHookInstalled(value, 1), "late dex 类初始化后 pending hook 没装上");
    Object hooked = value.invoke(null, "x");
    check("hook4(dex4-orig:x)".equals(hooked), "首次调用未命中 hook: " + hooked);
    check(afterInstallCalls.get() == 1, "hook 调用次数应为 1，实际 " + afterInstallCalls.get());

    Albatross.unhookClass(AfterInstallDexTargetHook.class, lateLoader, lateClass);
    check(Albatross.getMethodHookCount(value) == 0,
        "unhook 后方法上仍有 hook: " + Albatross.getMethodHookCount(value));
    Object restored = value.invoke(null, "y");
    check("dex4-orig:y".equals(restored), "unhook 后应恢复原实现: " + restored);
    check(afterInstallCalls.get() == 1, "unhook 后 hook 仍被调用 " + afterInstallCalls.get() + " 次");

    /* 可见化 flush 之后仍必须保持原实现（残留的 toFix 条目不能把 hook 装回去）。 */
    Albatross.ensureClassInitialized(lateClass);
    check(Albatross.getMethodHookCount(value) == 0,
        "可见化 flush 后 hook 复活: " + Albatross.getMethodHookCount(value));
    Object afterVisibility = value.invoke(null, "z");
    check("dex4-orig:z".equals(afterVisibility), "可见化后应仍是原实现: " + afterVisibility);
    check(afterInstallCalls.get() == 1, "可见化后 hook 被调用 " + afterInstallCalls.get() + " 次");
  }

  /** pending 目标是实例方法：不走静态方法那条 resolution stub / toFix 分支。 */
  static void caseInstanceMethodPending() throws Throwable {
    ClassLoader appLoader = PendingHookTest.class.getClassLoader();
    int r = Albatross.hookClass(InstanceDexTargetHook.class, appLoader, null, null);
    check(r == 0, "dex 还没加载时 hookClass 应返回 0，实际 " + r);

    ClassLoader lateLoader = loadRenamedDex(appLoader, DESC_G, DESC_H, NAME_H);
    Class<?> lateClass = Class.forName(NAME_H, true, lateLoader);
    Object instance = lateClass.getDeclaredConstructor().newInstance();
    Method value = lateClass.getDeclaredMethod("value", String.class);
    check(awaitHookInstalled(value, 1), "实例方法的 pending hook 没装上");
    Object hooked = value.invoke(instance, "q");
    check("ihook(dex6-orig:q)".equals(hooked), "实例方法 hook 未生效: " + hooked);
    check(instanceCalls.get() == 1, "hook 调用次数应为 1，实际 " + instanceCalls.get());

    Albatross.unhookClass(InstanceDexTargetHook.class, lateLoader, lateClass);
    Object restored = value.invoke(instance, "r");
    check("dex6-orig:r".equals(restored), "unhook 后应恢复原实现: " + restored);
    check(instanceCalls.get() == 1, "unhook 后 hook 仍被调用 " + instanceCalls.get() + " 次");
  }

  /**
   * 目标类 {@code <clinit>} 抛异常：InitializeClass 返回 false，回调不应触发、进程不能崩。
   * 失败初始化不会再次发生（类进入 erroneous 状态），登记不会再有回调；这条用例只钉"不装钩、
   * 不崩"两点，同进程重跑时跳过（第一轮的登记仍在，hooker 也还带着已 hook 标记）。
   */
  static void caseClinitFailure() throws Throwable {
    if (clinitFailureCaseRan) {
      throw TestRunner.skip("同进程重跑：clinit 失败的 pending 登记已经留在表里，无法再构造首次路径");
    }
    clinitFailureCaseRan = true;
    ClassLoader appLoader = PendingHookTest.class.getClassLoader();
    int r = Albatross.hookClass(ClinitFailTargetHook.class, appLoader, null, null);
    check(r == 0, "dex 还没加载时 hookClass 应返回 0，实际 " + r);

    ClassLoader lateLoader = loadRenamedDex(appLoader, DESC_I, DESC_J, NAME_J);
    Class<?> lateClass = Class.forName(NAME_J, false, lateLoader);
    Method value = lateClass.getDeclaredMethod("value", String.class);
    boolean failed = false;
    try {
      Class.forName(NAME_J, true, lateLoader);
    } catch (Throwable expected) {
      failed = true;
    }
    check(failed, "目标类 <clinit> 抛异常，Class.forName(initialize=true) 应失败");
    check(Albatross.getMethodHookCount(value) == 0,
        "类初始化失败时不应装钩，实际 " + Albatross.getMethodHookCount(value));
    check(clinitFailCalls.get() == 0, "类初始化失败时 hook 被调用 " + clinitFailCalls.get() + " 次");
  }

  // ---------- 造"还没加载的 dex"：复制 APK 里的定义 dex、等长改名、重算校验 ----------

  /**
   * 轮询等待 pending hook 落地。触发点在类初始化完成时（native `InitializeClass` 钩子；
   * ≤14 还能从 FixupStaticTrampolines 那条路进来），都在初始化线程上、不需要业务先调用。
   */
  private static boolean awaitHookInstalled(Method targetMethod, int expect)
      throws InterruptedException {
    for (int i = 0; i < 200; i++) {
      if (Albatross.getMethodHookCount(targetMethod) == expect)
        return true;
      Thread.sleep(5);
    }
    return false;
  }

  /**
   * 把 APK 里定义 {@code fromDesc} 的那个 dex 复制出来，类描述符等长替换成 {@code toDesc}，
   * 重算 SHA-1 签名与 Adler32 校验和后交给 {@link dalvik.system.DexClassLoader}，
   * 返回能定义 {@code targetName} 的 loader。
   */
  private static ClassLoader loadRenamedDex(ClassLoader parent, String fromDesc, String toDesc,
      String targetName) throws Throwable {
    if (fromDesc.length() != toDesc.length())
      throw new AssertionError("改名必须等长（不能改 dex 内部偏移）");
    String apk = locateApk();
    if (apk == null)
      throw TestRunner.skip("找不到自身 APK 路径（APK 广播流程与 --java 流程之外无法定位）");
    List<String> dexEntries = new ArrayList<>();
    try (ZipFile zip = new ZipFile(apk)) {
      Enumeration<? extends ZipEntry> entries = zip.entries();
      while (entries.hasMoreElements()) {
        ZipEntry entry = entries.nextElement();
        String name = entry.getName();
        if (name.startsWith("classes") && name.endsWith(".dex"))
          dexEntries.add(name);
      }
      for (String entryName : dexEntries) {
        ZipEntry entry = zip.getEntry(entryName);
        byte[] dex = readAll(zip.getInputStream(entry));
        if (!contains(dex, fromDesc.getBytes("UTF-8")))
          continue;
        byte[] patched = patchClassDescriptor(dex, fromDesc, toDesc);
        if (patched == null)
          continue;
        ClassLoader loader;
        if (android.os.Build.VERSION.SDK_INT >= 26) {
          /* API 34+ 的 ART 拒绝加载**可写**的 dex 文件（"Writable dex file ... is not
           * allowed"），APK 广播路径会因此失败；内存 dex 没有文件权限问题，26+ 统一走它。 */
          loader = new dalvik.system.InMemoryDexClassLoader(
              java.nio.ByteBuffer.wrap(patched), parent);
        } else {
          File out = writeTempDex(patched, entryName);
          // API 24/25 没有内存 dex；顺手去掉写权限，行为与新版一致。
          out.setWritable(false, false);
          loader = new dalvik.system.DexClassLoader(out.getAbsolutePath(), null, null, parent);
        }
        try {
          Class.forName(targetName, false, loader);
          return loader;
        } catch (Throwable t) {
          // 这个 dex 只是"引用"了目标类（改名后不存在 class_def），换下一个
        }
      }
    }
    throw new AssertionError("APK 里没有定义 " + fromDesc + " 的 dex（用例需要它）");
  }

  /** 等长替换类描述符再重算 dex 头里的 signature/checksum（dex 格式：签名从 32 起、校验从 12 起）。 */
  private static byte[] patchClassDescriptor(byte[] dex, String fromDesc, String toDesc)
      throws Throwable {
    byte[] from = fromDesc.getBytes("UTF-8");
    byte[] to = toDesc.getBytes("UTF-8");
    int offset = indexOf(dex, from);
    if (offset < 0)
      return null;
    System.arraycopy(to, 0, dex, offset, to.length);
    MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
    sha1.update(dex, 32, dex.length - 32);
    System.arraycopy(sha1.digest(), 0, dex, 12, 20);
    Adler32 adler = new Adler32();
    adler.update(dex, 12, dex.length - 12);
    long checksum = adler.getValue();
    dex[8] = (byte) (checksum & 0xff);
    dex[9] = (byte) ((checksum >> 8) & 0xff);
    dex[10] = (byte) ((checksum >> 16) & 0xff);
    dex[11] = (byte) ((checksum >> 24) & 0xff);
    return dex;
  }

  private static File writeTempDex(byte[] dex, String entryName) throws Throwable {
    File dir = null;
    Context context = Albatross.currentApplication();
    if (context != null && context.getCacheDir() != null && context.getCacheDir().canWrite())
      dir = context.getCacheDir();
    if (dir == null) {
      String tmp = System.getProperty("java.io.tmpdir");
      if (tmp != null) {
        File candidate = new File(tmp);
        if (candidate.isDirectory() && candidate.canWrite())
          dir = candidate;
      }
    }
    if (dir == null) {
      /* --java 流程（原生宿主）没有 Context，tmpdir 可能是 /tmp 这种不存在/只读的路径：
       * 退到 APK 所在目录（runner 推到 /data/local/tmp 下，root 可写）。 */
      File apk = new File(locateApk());
      File parent = apk.getParentFile();
      if (parent != null && parent.canWrite())
        dir = parent;
    }
    if (dir == null)
      throw TestRunner.skip("找不到可写的临时目录，无法构造延迟加载的 dex");
    File out = File.createTempFile("pending-hook-", ".dex", dir);
    try (FileOutputStream fos = new FileOutputStream(out)) {
      fos.write(dex);
    }
    return out;
  }

  private static byte[] readAll(java.io.InputStream in) throws Throwable {
    try (java.io.InputStream input = in) {
      java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
      byte[] buffer = new byte[8192];
      int read;
      while ((read = input.read(buffer)) > 0)
        out.write(buffer, 0, read);
      return out.toByteArray();
    }
  }

  private static boolean contains(byte[] haystack, byte[] needle) {
    return indexOf(haystack, needle) >= 0;
  }

  private static int indexOf(byte[] haystack, byte[] needle) {
    outer:
    for (int i = 0; i + needle.length <= haystack.length; i++) {
      for (int j = 0; j < needle.length; j++) {
        if (haystack[i + j] != needle[j])
          continue outer;
      }
      return i;
    }
    return -1;
  }

  private static boolean isClassMissing(ClassLoader loader, String className) {
    try {
      Class.forName(className, false, loader);
      return false;
    } catch (ClassNotFoundException e) {
      return true;
    } catch (Throwable t) {
      return true;
    }
  }

  private static String locateApk() {
    Context context = Albatross.currentApplication();
    if (context != null) {
      String path = context.getPackageCodePath();
      if (path != null && new File(path).exists())
        return path;
    }
    String classpath = System.getProperty("java.class.path");
    if (classpath != null) {
      for (String part : classpath.split(":")) {
        if (part.endsWith(".apk") && new File(part).exists())
          return part;
      }
    }
    return null;
  }

  private static void check(boolean condition, String message) {
    if (!condition) {
      throw new AssertionError(message);
    }
  }
}
