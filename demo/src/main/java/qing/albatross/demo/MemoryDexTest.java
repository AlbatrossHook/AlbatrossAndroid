package qing.albatross.demo;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import dalvik.system.DexClassLoader;
import qing.albatross.core.Albatross;

/**
 * 内存 dex 加载（Albatross.loadMemoryDexClassLoader）的多 dex 支持验证。
 *
 * 靶子就是自身 APK（app-debug.apk 有十几个 classes*.dex，条目全部 deflate 压缩）：
 *  1. 多 dex 归档必须能建出 loader（改造前把整个 APK 当一个 dex 传，直接返回 null）；
 *  2. "只出现在末尾 classesN.dex"的类必须由这个 loader 定义 —— 用文件加载
 *     (DexClassLoader) 逐个 dex 枚举类名集合作 oracle 求差集，拿出只属于末尾 dex
 *     的类，才能真正证明末尾 dex 也进了 loader，而不是只加载了 classes.dex；
 *  3. 裸 dex 路径（classes.dex 单独解出来加载）回归；不存在的类必须抛
 *     ClassNotFoundException。
 *
 * 两条测试流程都能跑（类名以 Test 结尾 + static test() 会被自动发现）：
 *  - APK 广播流程：Context.getPackageCodePath() 定位已安装 APK；
 *  - --java 流程（原生宿主 进程内建 JVM）：java.class.path 就是 APK。
 */
public class MemoryDexTest {

  private static String apkPath;
  private static List<String> dexNames;
  private static final List<Set<String>> perDexClasses = new ArrayList<>();

  public static void test() {
    apkPath = locateApk();
    if (apkPath == null) {
      throw TestRunner.skip("找不到自身 APK 路径（APK 广播流程与 --java 流程之外无法定位）");
    }
    TestRunner.run("loadMultiDexApk", MemoryDexTest::caseLoadMultiDexApk);
    TestRunner.run("antiDetectionTrace", MemoryDexTest::caseAntiDetectionTrace);
    TestRunner.run("singleRawDex", MemoryDexTest::caseSingleRawDex);
    TestRunner.run("missingClass", MemoryDexTest::caseMissingClass);
    TestRunner.run("missingPath", MemoryDexTest::caseMissingPath);
  }

  /** 多 dex APK：末尾 dex 的独占类必须能由内存 loader 定义。 */
  static void caseLoadMultiDexApk() throws Throwable {
    ensurePerDexClasses();
    if (dexNames.size() < 2) {
      throw TestRunner.skip("自身 APK 不是多 dex(" + dexNames + ")，用例退化");
    }
    List<String> candidates = lastDexOnlyClasses(8);
    if (candidates.isEmpty()) {
      throw TestRunner.skip("末尾 dex 没有独占类，无法证明多 dex");
    }
    ClassLoader loader = loadInMemory(apkPath, null);
    Class<?> loaded = loadFirstOf(loader, candidates);
    check(loaded != null, "末尾 dex 的独占类全部加载失败: " + candidates);
    check(loaded.getClassLoader() == loader,
        "类不是由内存 loader 定义: " + loaded + " <- " + loaded.getClassLoader());
    check(Class.forName(loaded.getName()) != loaded, "与父加载器的类是同一个: " + loaded.getName());
    Albatross.log("memory dex ok: " + dexNames + " last-only=" + loaded.getName());
  }

  /**
   * 反检测收尾：内存加载之后不能再多出任何 [anon:dalvik-DEX data] 映射 —— ART 给每个
   * buffer 建的那份匿名拷贝要么被改名（伪装成 .bss）、要么被抹掉 dex 魔数，两者都由
   * native 侧收尾负责。多 dex 时相邻拷贝会被内核合并成一个大 VMA，收尾若按"单个 dex
   * 的页对齐大小"匹配就会整体漏掉，症状正是这里残留的 dalvik-DEX 映射
   * 。
   *
   * 只验"名字/映射没了"：魔数是否抹除要读 /proc/self/mem，Java 层不可靠，由
   * test/dex_copy_cleanup_test.cpp（host/设备 native 单测）与现场 /proc 取证覆盖。
   */
  static void caseAntiDetectionTrace() throws Throwable {
    List<String> before = dalvikDexVmAs();
    loadInMemory(apkPath, null);
    List<String> after = dalvikDexVmAs();
    List<String> leaked = new ArrayList<>(after);
    leaked.removeAll(before);
    check(leaked.isEmpty(), "反检测收尾漏掉 dalvik-DEX 映射: " + leaked);
    Albatross.log("memory dex anti-detect ok: dalvik-DEX vmas " + before.size() + " -> " + after.size());
  }

  /** /proc/self/maps 里所有名字带 dalvik-DEX 的 VMA（按 "起-止" 记，便于比对新增）。 */
  private static List<String> dalvikDexVmAs() throws Throwable {
    List<String> found = new ArrayList<>();
    try (BufferedReader reader = new BufferedReader(new FileReader("/proc/self/maps"))) {
      String line;
      while ((line = reader.readLine()) != null) {
        if (!line.contains("dalvik-DEX")) {
          continue;
        }
        int space = line.indexOf(' ');
        if (space > 0) {
          found.add(line.substring(0, space));
        }
      }
    }
    return found;
  }

  /** 裸 dex 路径回归：classes.dex 单独解出来也能加载（顺带覆盖带 librarySearchPath 的构造器）。 */
  static void caseSingleRawDex() throws Throwable {
    ensurePerDexClasses();
    File dir = tempDir();
    String firstName = dexNames.get(0);
    File dexFile = extractEntry(firstName, dir);
    try {
      ClassLoader loader = loadInMemory(dexFile.getAbsolutePath(), dir.getAbsolutePath());
      check(loader != null, "裸 dex 加载失败: " + dexFile);
      Set<String> classes = perDexClasses.get(0);
      check(!classes.isEmpty(), firstName + " 里没有类");
      List<String> candidates = new ArrayList<>(classes);
      Collections.sort(candidates);
      Class<?> loaded = loadFirstOf(loader, candidates.subList(0, Math.min(8, candidates.size())));
      check(loaded != null, firstName + " 的类加载失败: " + candidates);
      check(loaded.getClassLoader() == loader, "裸 dex 的类不是由该 loader 定义: " + loaded);
      Albatross.log("memory dex raw ok: " + firstName + " -> " + loaded.getName());
    } finally {
      dexFile.delete();
    }
  }

  /** 不存在的类必须抛 ClassNotFoundException（loader 正常工作而不是"什么都能加载"）。 */
  static void caseMissingClass() throws Throwable {
    ensurePerDexClasses();
    ClassLoader loader = loadInMemory(apkPath, null);
    try {
      loader.loadClass("qing.albatross.demo.Missing" + System.nanoTime());
      check(false, "不存在的类竟然加载成功");
    } catch (ClassNotFoundException expected) {
      Albatross.log("memory dex missing class ok");
    }
  }

  /**
   * 路径不存在：必须干净地返回 null 且不抛异常（Java 侧靠 null 回退 DexClassLoader，
   * native 侧会打一行 "archive load failed" 日志——这也是 native AlbLog→logcat 链路的
   * 阳性对照，反检测收尾的异常日志同样走这条链路）。
   */
  static void caseMissingPath() throws Throwable {
    ClassLoader system = ClassLoader.getSystemClassLoader();
    ClassLoader bootParent = system != null ? system.getParent() : null;
    ClassLoader loader = Albatross.loadMemoryDexClassLoader(
        "/data/local/tmp/albatross-no-such-dex-" + System.nanoTime() + ".dex", null, bootParent, null);
    check(loader == null, "不存在的路径竟然建出了 loader: " + loader);
    Albatross.log("memory dex missing path ok");
  }

  private static ClassLoader loadInMemory(String path, String librarySearchPath) {
    // parent 用 BootClassLoader：父委派会从 app loader 里把同名类直接"借"出来，
    // 那样就无法区分内存 loader 到底有没有定义这个类
    ClassLoader system = ClassLoader.getSystemClassLoader();
    ClassLoader bootParent = system != null ? system.getParent() : null;
    ClassLoader loader = Albatross.loadMemoryDexClassLoader(path, librarySearchPath, bootParent, null);
    check(loader != null, "loadMemoryDexClassLoader 返回 null: " + path);
    return loader;
  }

  private static Class<?> loadFirstOf(ClassLoader loader, List<String> candidates) {
    for (String name : candidates) {
      try {
        return loader.loadClass(name.replace('/', '.'));
      } catch (Throwable ignored) {
        // 换下一个候选：某些类可能依赖 boot 之外的其它加载器，不能代表 loader 失效
      }
    }
    return null;
  }

  private static void check(boolean condition, String message) {
    if (!condition) {
      throw new AssertionError(message);
    }
  }

  /** 定位自身 APK：广播流程用已安装包路径，--java 流程用 classpath。 */
  private static String locateApk() {
    Context context = Albatross.currentApplication();
    if (context != null) {
      String path = context.getPackageCodePath();
      if (path != null && new File(path).exists()) {
        return path;
      }
    }
    String classpath = System.getProperty("java.class.path");
    if (classpath != null) {
      for (String part : classpath.split(":")) {
        if (part.endsWith(".apk") && new File(part).exists()) {
          return part;
        }
      }
    }
    return null;
  }

  private static File tempDir() {
    Context context = Albatross.currentApplication();
    // 有 Context 时用 code cache（动态加载 dex 的规范位置）；原生宿主没有 Context，
    // 用进程工作目录（java 测试宿主 在测试目录下启动，可写）
    File dir = context != null ? context.getCodeCacheDir() : new File(".").getAbsoluteFile();
    if (dir == null || !dir.isDirectory() || !dir.canWrite()) {
      throw TestRunner.skip("临时目录不可写: " + dir);
    }
    return dir;
  }

  /**
   * 解出全部 classes*.dex 到临时文件，逐个用 DexClassLoader 枚举类名（缓存）。
   * 逐 dex 枚举是判定"类只属于某个 dex"的唯一可靠办法：文件加载一个 APK 时
   * dexElements 是"一个路径一个元素"，entries() 给的是全部 dex 的并集。
   */
  private static synchronized void ensurePerDexClasses() throws Throwable {
    if (!perDexClasses.isEmpty()) {
      return;
    }
    File dir = tempDir();
    List<String> names = new ArrayList<>();
    try (ZipFile zip = new ZipFile(apkPath)) {
      Enumeration<? extends ZipEntry> entries = zip.entries();
      while (entries.hasMoreElements()) {
        String name = entries.nextElement().getName();
        if (dexNumber(name) > 0) {
          names.add(name);
        }
      }
      Collections.sort(names, new Comparator<String>() {
        @Override
        public int compare(String left, String right) {
          return dexNumber(left) - dexNumber(right);
        }
      });
      for (String name : names) {
        File dexFile = new File(dir, "albatross-memorydex-" + name.replace('/', '_'));
        try {
          copyEntry(zip, name, dexFile);
          perDexClasses.add(classesOfDexFile(dexFile));
        } finally {
          dexFile.delete();
        }
      }
    }
    dexNames = names;
  }

  /** 只出现在末尾 dex、前面所有 dex 都没有的类（升序，最多 limit 个）。 */
  private static List<String> lastDexOnlyClasses(int limit) {
    Set<String> others = new HashSet<>();
    for (int i = 0; i < perDexClasses.size() - 1; i++) {
      others.addAll(perDexClasses.get(i));
    }
    Set<String> last = new HashSet<>(perDexClasses.get(perDexClasses.size() - 1));
    last.removeAll(others);
    List<String> sorted = new ArrayList<>(last);
    Collections.sort(sorted);
    return sorted.subList(0, Math.min(limit, sorted.size()));
  }

  private static File extractEntry(String entryName, File dir) throws Throwable {
    File out = new File(dir, "albatross-memorydex-" + entryName.replace('/', '_'));
    try (ZipFile zip = new ZipFile(apkPath)) {
      copyEntry(zip, entryName, out);
    }
    return out;
  }

  private static void copyEntry(ZipFile zip, String entryName, File out) throws Throwable {
    ZipEntry entry = zip.getEntry(entryName);
    if (entry == null) {
      throw new AssertionError("APK 里没有 " + entryName);
    }
    byte[] buffer = new byte[64 * 1024];
    try (InputStream in = zip.getInputStream(entry); FileOutputStream os = new FileOutputStream(out)) {
      int n;
      while ((n = in.read(buffer)) > 0) {
        os.write(buffer, 0, n);
      }
    }
    // ART 拒绝加载可写的 dex 文件（API 35+ 强制：SecurityException
    // "Writable dex file ... is not allowed"），解出来立刻去掉写权限
    if (!out.setReadOnly()) {
      Albatross.log("dextool: setReadOnly failed: " + out);
    }
  }

  /** 单 dex 文件的类名集合（内部名，'/' 分隔）；DexClassLoader 当 oracle。 */
  private static Set<String> classesOfDexFile(File dexFile) throws Throwable {
    // API 26（Android 8.0）上 DexClassLoader 的 optimizedDirectory 传 null 会触发 NPE，
    // 传 dex 所在临时目录对所有版本安全（API 27+ 忽略该参数）。
    DexClassLoader loader = new DexClassLoader(dexFile.getAbsolutePath(),
        dexFile.getParentFile().getAbsolutePath(), null,
        MemoryDexTest.class.getClassLoader());
    Set<String> names = new HashSet<>();
    Field pathListField = Class.forName("dalvik.system.BaseDexClassLoader").getDeclaredField("pathList");
    pathListField.setAccessible(true);
    Object pathList = pathListField.get(loader);
    Field dexElementsField = pathList.getClass().getDeclaredField("dexElements");
    dexElementsField.setAccessible(true);
    for (Object element : (Object[]) dexElementsField.get(pathList)) {
      Field dexFileField = element.getClass().getDeclaredField("dexFile");
      dexFileField.setAccessible(true);
      Object dex = dexFileField.get(element);
      if (dex == null) {
        continue;
      }
      Method entriesMethod = dex.getClass().getMethod("entries");
      Enumeration<String> entries = (Enumeration<String>) entriesMethod.invoke(dex);
      while (entries.hasMoreElements()) {
        names.add(entries.nextElement());
      }
    }
    return names;
  }

  /** classes.dex -> 1，classesN.dex -> N，其它 -> -1（与 native 侧的过滤规则一致）。 */
  private static int dexNumber(String entryName) {
    if (entryName.equals("classes.dex")) {
      return 1;
    }
    if (!entryName.startsWith("classes") || !entryName.endsWith(".dex")) {
      return -1;
    }
    String middle = entryName.substring("classes".length(), entryName.length() - ".dex".length());
    if (middle.isEmpty()) {
      return -1;
    }
    int value = 0;
    for (int i = 0; i < middle.length(); i++) {
      char c = middle.charAt(i);
      if (c < '0' || c > '9') {
        return -1;
      }
      value = value * 10 + (c - '0');
    }
    return value >= 1 ? value : -1;
  }
}
