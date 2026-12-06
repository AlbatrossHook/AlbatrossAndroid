/*
 * Copyright 2025 QingWan (qingwanmail@foxmail.com)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package qing.albatross.core;

import static qing.albatross.annotation.CallWay.CURRENT;
import static qing.albatross.annotation.ExecutionOption.*;
import static qing.albatross.core.InstructionListener.hookInstructionNative;
import static qing.albatross.reflection.ReflectUtils.getArgumentTypesFromString;

import android.annotation.SuppressLint;
import android.app.Application;
import android.app.Instrumentation;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.os.Build;
import android.os.Process;
import android.os.Debug;
import android.os.Handler;
import android.util.ArrayMap;
import android.util.ArraySet;
import android.util.Log;

import java.lang.annotation.Annotation;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.ConcurrentModificationException;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import dalvik.system.BaseDexClassLoader;
import dalvik.system.DexFile;
import qing.albatross.annotation.Alias;
import qing.albatross.annotation.ArgumentTypeSlot;
import qing.albatross.annotation.ByName;
import qing.albatross.annotation.ConstructorBackup;
import qing.albatross.annotation.ConstructorHook;
import qing.albatross.annotation.ConstructorHookBackup;
import qing.albatross.annotation.DefOption;
import qing.albatross.annotation.ExecutionOption;
import qing.albatross.annotation.FieldRef;
import qing.albatross.annotation.FuzzyMatch;
import qing.albatross.annotation.MethodBackup;
import qing.albatross.annotation.MethodHook;
import qing.albatross.annotation.MethodHookBackup;
import qing.albatross.annotation.ParamInfo;
import qing.albatross.annotation.ExecutionMode;
import qing.albatross.annotation.StaticMethodBackup;
import qing.albatross.annotation.StaticMethodHook;
import qing.albatross.annotation.StaticMethodHookBackup;
import qing.albatross.annotation.TargetClass;
import qing.albatross.classloader.BaseDexClassLoaderH;
import qing.albatross.classloader.ClassLoaderHook;
import qing.albatross.classloader.DexCacheH;
import qing.albatross.classloader.DexPathList;
import qing.albatross.classloader.Element;
import qing.albatross.common.AppMetaInfo;
import qing.albatross.common.HookResult;
import qing.albatross.common.SafeToString;
import qing.albatross.exception.AlbatrossErr;
import qing.albatross.exception.AlbatrossException;
import qing.albatross.exception.CheckParameterTypesResult;
import qing.albatross.exception.FieldException;
import qing.albatross.exception.FieldExceptionReason;
import qing.albatross.exception.FindMethodException;
import qing.albatross.exception.HookInterfaceErr;
import qing.albatross.exception.HookerStructErr;
import qing.albatross.exception.MethodException;
import qing.albatross.exception.MethodExceptionReason;
import qing.albatross.exception.MirrorExtendErr;
import qing.albatross.exception.NotNativeBackupErr;
import qing.albatross.exception.RedundantFieldErr;
import qing.albatross.exception.RedundantMethodErr;
import qing.albatross.exception.RepetitiveBackupErr;
import qing.albatross.exception.RequiredClassErr;
import qing.albatross.exception.RequiredFieldErr;
import qing.albatross.exception.RequiredThisErr;
import qing.albatross.exception.RequiredInstanceErr;
import qing.albatross.exception.RequiredMethodErr;
import qing.albatross.exception.VirtualCallBackupErr;
import qing.albatross.reflection.BooleanFieldDef;
import qing.albatross.reflection.BooleanMethodDef;
import qing.albatross.reflection.ByteFieldDef;
import qing.albatross.reflection.CharFieldDef;
import qing.albatross.reflection.ConstructorDef;
import qing.albatross.reflection.DoubleFieldDef;
import qing.albatross.reflection.FieldDef;
import qing.albatross.reflection.FloatFieldDef;
import qing.albatross.reflection.IntFieldDef;
import qing.albatross.reflection.IntMethodDef;
import qing.albatross.reflection.LongFieldDef;
import qing.albatross.reflection.MethodDef;
import qing.albatross.reflection.ReflectUtils;
import qing.albatross.reflection.ReflectionBase;
import qing.albatross.reflection.ShortFieldDef;
import qing.albatross.reflection.StaticBoolFieldDef;
import qing.albatross.reflection.StaticByteFieldDef;
import qing.albatross.reflection.StaticCharFieldDef;
import qing.albatross.reflection.StaticDoubleFieldDef;
import qing.albatross.reflection.StaticFieldDef;
import qing.albatross.reflection.StaticFloatFieldDef;
import qing.albatross.reflection.StaticIntConstFieldDef;
import qing.albatross.reflection.StaticIntFieldDef;
import qing.albatross.reflection.StaticIntMethodDef;
import qing.albatross.reflection.StaticLongFieldDef;
import qing.albatross.reflection.StaticMethodDef;
import qing.albatross.reflection.StaticShortFieldDef;
import qing.albatross.reflection.StaticVoidMethodDef;
import qing.albatross.reflection.VoidMethodDef;
import qing.albatross.search.FieldCallback;
import qing.albatross.search.FieldSearchCallback;
import qing.albatross.search.MethodSearchCallback;
import qing.albatross.search.SearchCallback;
import qing.albatross.search.SearchClassCallback;

public final class Albatross {

  private Albatross() {
  }

  static class _$ {
    public static int s1;
    public static int s2;
    static int s3;
    Object i1;
    int i2;
    char i3;
    long i4;
    float i5;

    native void iMethod1();

    native void iMethod2();

    native void iMethod3();

    native void iMethod4();

    private static final native int sMethod5();

    private static final native int sMethod6();

    static native void iMethod7();
  }

  static class _$2 {
    static int s1;
    Object i1;
    int i2;
    char i3;

    native void iMethod4();

    private static final native int sMethod5();

    private static final native int sMethod6();

    static native void iMethod7();
  }

  private enum InitResultFlag {
    INIT_OK(1),
    BACKUP_CALL_JIT(2),
    REPLACE_ENSURE_CLASS_INIT(4),
    AOT_SUPPORTED(8),
    INS_ENABLE(0x10),
    JIT_SUPPORTED(0x20);

    private final int mask;

    InitResultFlag(int mask) {
      this.mask = mask;
    }

    public boolean isSet(int initResult) {
      return (initResult & mask) != 0;
    }
  }


  // String constants
  public static final String HOOK_SUFFIX = "$Hook";
  public static final String BACKUP_SUFFIX = "$Backup";
  public static final String TAG = Albatross.class.getSimpleName();
  /* 引导键名（native 侧 JNI_OnLoad 按同一串读）：不要带产品名——它们进 dex 的
   * string_ids，是稳定指纹。改名构建由命名空间派生表覆盖。 */
  public static final String INIT_FLAGS_KEY = "albatross_init_flags";
  /** JNI_OnLoad 在 System.loadLibrary 内部运行，拿不到注入链路的 register_class；
   * embedded 模式（APK 自带框架）靠这个属性把本类的运行时名字带过去。发布构建把
   * 包前缀整体改名后，native 再按 canonical 名字 FindClass 会找不到类，导致一个
   * native 都没注册（getRuntimeISA/initRpcClass 全 UnsatisfiedLinkError）。 */
  public static final String CORE_CLASS_KEY = "albatross.core_class";

  // Status constants
  public static final int STATUS_INIT_OK = 1;
  public static final int STATUS_DISABLED = 2;
  public static final int STATUS_NOT_INIT = 4;
  public static final int STATUS_INIT_FAIL = 8;

  /**
   * 完整框架（ART/Java Hook、注入、AlbatrossManager）支持的最低 Android API 级别：
   * Android 8.0（API 26）。低于该版本在初始化入口友好拒载。
   */
  public static final int MIN_SUPPORTED_SDK = Build.VERSION_CODES.O;


  // Special return values
  public static final int CLASS_ALREADY_HOOK = -1000000000;
  public static final int REDUNDANT_ELEMENT = -1000000001;

  // Search flags
  public static final int SEARCH_STATIC = 1;
  public static final int SEARCH_INSTANCE = 2;
  public static final int SEARCH_ALL = SEARCH_STATIC | SEARCH_INSTANCE;


  //note:these two fields must be placed right next to each other!
  public static int initStatus = STATUS_NOT_INIT;
  public static boolean initClass = false;

  public static boolean loaderFromCaller = false;

  /**
   * Gets the target class for a hooker class based on its TargetClass annotation.
   *
   * @param hooker the hooker class to get target class for
   * @return the target class, or null if no TargetClass annotation is present
   */
  public static Class<?> getHookerTargetClass(Class<?> hooker) {
    TargetClass targetClass = hooker.getAnnotation(TargetClass.class);
    if (targetClass != null) {
      return getTargetClassFromAnnotation(targetClass, null);
    }
    return null;
  }

  private static boolean checkTargetClass(Set<Class<?>> dependencies, Class<?> hooker, Class<?> expectClass) throws AlbatrossErr {
    if (expectClass != null) {
      while (hooker.isArray() && expectClass.isArray()) {
        hooker = hooker.getComponentType();
        expectClass = expectClass.getComponentType();
      }
    }
    TargetClass targetClass = hooker.getAnnotation(TargetClass.class);
    if (targetClass != null) {
      Class<?> t = getTargetClassFromAnnotation(targetClass, expectClass.getClassLoader());
      if (t == null || t == TargetClass.class) {
        t = expectClass;
      } else {
        if (!t.isAssignableFrom(expectClass)) {
          return false;
        }
        if (t.isInterface())
          t = expectClass;
      }
      if (dependencies != null) {
        if (addAssignableHooker(hooker, t)) {
          dependencies.add(hooker);
        }
      }
      return true;
    }
    return false;
  }

  @Alias("checkMethodReturn")
  private static Set<Class<?>> checkMethodReturn(Set<Class<?>> dependencies, Object original, Method replacement) throws AlbatrossException {
    Class<?> returnType = replacement.getReturnType();
    if (original instanceof Method) {
      Class<?> originalReturn = ((Method) original).getReturnType();
      if (!returnType.isAssignableFrom(originalReturn)) {
        FuzzyMatch fuzzyMatch = replacement.getAnnotation(FuzzyMatch.class);
        if (fuzzyMatch != null) {
          if (originalReturn.isPrimitive()) {
            if (ReflectUtils.isPrimMatch(returnType, originalReturn))
              return dependencies;
            throw new MethodException(replacement, MethodExceptionReason.WRONG_RETURN, "Incompatible return types. " + ((Method) original).getName() + ": " + originalReturn + ", " + replacement.getName() + ": " + returnType);
          }
        }
        if (!checkTargetClass(dependencies, returnType, originalReturn))
          throw new MethodException(replacement, MethodExceptionReason.WRONG_RETURN, "Incompatible return types. " + ((Method) original).getName() + ": " + originalReturn + ", " + replacement.getName() + ": " + returnType);
      }
    } else if (original instanceof Constructor) {
      if (!returnType.equals(void.class)) {
        throw new MethodException(replacement, MethodExceptionReason.WRONG_RETURN, "Incompatible return types. " + "<init>" + ": " + "V" + ", " + replacement.getName() + ": " + returnType);
      }
    }
    return dependencies;
  }

  // Architecture constants
  public static final int kArm = 1;
  public static final int kArm64 = 2;
  public static final int kX86 = 3;
  public static final int kX86_64 = 4;

  public static native int getRuntimeISA();

  public native static boolean initRpcClass(Class<?> clz);

  public static native boolean registerOceanTracker(Class<?> ocean);

  public static native boolean registerAlbNative(Class<?> AlbNative, Method m, Method enter, Method leave);

  public static boolean addAssignableHooker(Class<?> hooker, Class<?> targetClass) throws AlbatrossErr {
    int setResult = setHookerAssignableNative(hooker, targetClass);
    if (setResult > 0) {
      hookClassInternal(hooker, null, targetClass, null);
      return true;
    }
    return false;
  }

  private static Set<Class<?>> checkCompatibleMethods(Set<Class<?>> dependencies, Member original, Method replacement, String replacementName) throws AlbatrossException {
    ArrayList<Class<?>> originalParams;
    if (original instanceof Method) {
      Method originalMethod = (Method) original;
      originalParams = new ArrayList<>(Arrays.asList((originalMethod).getParameterTypes()));
      if (!Modifier.isStatic(originalMethod.getModifiers())) {
        originalParams.add(0, originalMethod.getDeclaringClass());
      }
    } else if (original instanceof Constructor) {
      Constructor<?> constructor = (Constructor<?>) original;
      originalParams = new ArrayList<>(Arrays.asList(constructor.getParameterTypes()));
      originalParams.add(0, constructor.getDeclaringClass());
    } else {
      throw new IllegalArgumentException("Type of target method is wrong");
    }
    ArrayList<Class<?>> replacementParams = new ArrayList<>(Arrays.asList(replacement.getParameterTypes()));
    boolean isReplaceStatic = Modifier.isStatic(replacement.getModifiers());
    if (!isReplaceStatic) {
      replacementParams.add(0, replacement.getDeclaringClass());
    }
    if (originalParams.size() != replacementParams.size()) {
      throw new MethodException(replacement, MethodExceptionReason.ARGUMENT_SIZE_NOT_MATCH, "Number of arguments don't match. original: " + originalParams.size() + ", " + replacementName + ": " + replacementParams.size());
    }
    for (int i = 0; i < originalParams.size(); i++) {
      Class<?> expectClass = replacementParams.get(i);
      Class<?> originalClz = originalParams.get(i);
      if (!expectClass.isAssignableFrom(originalClz)) {
        if (!checkTargetClass(dependencies, expectClass, originalClz))
          throw new MethodException(replacement, MethodExceptionReason.WRONG_ARGUMENT, "Incompatible argument #" + i + ":: " + originalClz + ", " + replacementName + ": " + expectClass);
      }
    }
    return dependencies;
  }

  /**
   * Replaces a target method with a hook method without creating a backup.
   *
   * @param target the target method to replace
   * @param hook   the hook method to replace with
   * @return true if the replacement was successful
   * @throws AlbatrossException if the replacement fails
   */
  public static boolean replace(Member target, Method hook) throws AlbatrossException {
    return backupAndHook(target, hook, null, true, true, null, DO_NOTHING, DO_NOTHING);
  }

  /**
   * Backs up a target method and replaces it with a hook method.
   *
   * @param target the target method to backup and replace
   * @param hook   the hook method to replace with
   * @param backup the backup method to store the original implementation
   * @return true if the backup and hook was successful
   * @throws AlbatrossException if the operation fails
   */
  public static boolean backupAndHook(Member target, Method hook, Method backup) throws AlbatrossException {
    return backupAndHook(target, hook, backup, true, true, null, DO_NOTHING, DO_NOTHING);
  }

  private static int hookDependency(Set<Class<?>> dependencies) throws HookerStructErr {
    return 0;
  }

  /**
   * 一次调用方发现的统计：found = 命中的调用方方法数（去重前），queued = 新入队待 decompile 数，
   * scannedClasses = 实际做过逐类精扫的类数（预过滤命中数；旧实现等于 app 类总数）。
   * <p>
   * 缓存都只在一次 preventMethodInlining 之内有效；递归展开调用方时复用它们
   * （Class.forName 是整个发现链路里最贵的部分）。
   */
  private static final class InlinePreventReport {
    int found;
    int queued;
    int scannedClasses;
    /** 已经展开过调用方的 callee 个数（= expanded.size()，日志用） */
    int expandedCount;
    /**
     * (callee → (dex 指针 → 该 dex 上的候选 method ref 索引))。递归展开调用方（≤5 层）时同一
     * callee 会被反复查询；`dexFileRefMethodsNative` 是一次 O(NumMethodIds) 的 strcmp 扫描，
     * 放到 report 里跨层复用，避免"每层每个 dex 重算一遍"。
     */
    final Map<Member, Map<Long, int[]>> dexRefs = new HashMap<>();
    /**
     * 本次发现里已经展开过调用方的 callee。**必须有**：addDecompileMethod 的去重只覆盖
     * "已入队 decompile"的方法（编译态），而**解释态**调用方刻意不入队（它们自己没有编译
     * 产物可撤），于是一旦调用方图里有菱形/环，同一条链会被反复展开 —— 每展开一次就是
     * 一次全 app dex 预过滤 + 逐类 Class.forName，层数（≤6）按分支因子相乘后是秒级×N，
     * 大 app 上直接把装钩拖成 ANR（实测现场：主线程等插件锁，持锁线程在
     * discoverCallers 里，ANR trace 里这条链重复了 8 层）。
     * <p>
     * 语义不变：同一个方法展开一次就够 —— 它"可能把 target（或把内联了 target 的方法）
     * 内联进去"的结论与从哪条路径走到它无关；toDecompileMethod.add 也幂等。
     * 只按 Member 等值去重（Executable.equals = 声明类 + 名字 + 参数表）。
     */
    final Set<Member> expanded = new HashSet<>();
  }

  /* ---- 异步调用方发现 ----
   *
   * 为什么需要：发现的成本 = "把 app 里所有含调用点的类加载起来 + 逐类 decompile"，
   * 大 app（doubao）上是秒级×几十个靶。launch 期间这些 hook 装在主线程上，会把 app agent
   * 的 init RPC（10s）直接拖超时，表现为 launch 注入失败。
   *
   * 语义：装钩本身仍然是同步完成的（entry 已经换掉，未来的内联也已被 kAccCompileDontBother
   * + TryBuildAndInline 钩子挡住）；异步补做的只是"撤销**装钩前已经存在**的内联副本"。
   * 所以开启后最多有一个"内联副本还活着"的窗口，窗口内命中会漏，窗口过后完整。
   *
   * 默认关闭（测试等需要"装钩即完整"的场景保持同步）；app agent 在 init/attach 按阶段开启。
   * 插件生命周期回调（beforeNewApplication 等）装钩时必须走异步：那里可能持着插件锁、或直接
   * 跑在 app 主线程上，同步发现会把进程拖成 ANR（见 runWithAsyncInlinePrevent）。
   * 需要确定性的调用方用 flushInlinePrevent() 等队列排空。
   */
  private static volatile boolean inline_prevent_async = false;
  /* 阻塞队列（不是 ConcurrentLinkedQueue + sleep 轮询）：worker 空闲时应当真的睡下去 ——
   * 50ms 轮询既白烧 CPU，也是一个可采样的"周期性唤醒线程"特征（反检测场景要避免）。 */
  private static final java.util.concurrent.LinkedBlockingQueue<Member> inlinePreventQueue =
      new java.util.concurrent.LinkedBlockingQueue<>();
  private static final java.util.concurrent.atomic.AtomicInteger inlinePreventPending =
      new java.util.concurrent.atomic.AtomicInteger();
  private static volatile Thread inlinePreventWorker = null;
  /* 空闲多久后 worker 自行退出（毫秒）。hook 装完、队列排空后就没有新工作，线程没必要常驻：
   * 常驻线程本身是检测面（见 ensureInlinePreventWorker 的线程名说明）。**不是 final**：回归用例
   * InlineAsyncPreventTest 会把它临时调小，验证"空闲退出 + 入队重启"。 */
  private static volatile long inlinePreventIdleTimeoutMs = 60L * 1000;

  /** 开启/关闭异步调用方发现（默认关闭） */
  public static void setInlinePreventAsync(boolean async) {
    inline_prevent_async = async;
    if (async)
      ensureInlinePreventWorker();
  }

  public static boolean isInlinePreventAsync() {
    return inline_prevent_async;
  }

  /* 线程级覆盖：只影响当前线程的"入队还是就地发现"决策，入队后的发现与 decompile 仍在共享
   * worker 上跑。
   *
   * 为什么需要它：全局开关是 app agent 按阶段打开的（attach 立即、
   * launch/patch 要等 Instrumentation 钩子/checkApplicationCreate），而插件可以在那之前通过
   * RPC（append_plugin）被加载 —— 插件生命周期回调装钩时还是同步分支，持着插件锁在
   * hookClass → discoverCallers 里跑 39.8s（大 app 全量 168 万次命中），主线程随后撞锁 = ANR。
   * 修法不是把回调延后（before 语义会丢），而是让这次装钩入队、稍后由 worker 撤销既有内联副本。
   *
   * 又不能简单在 agent 早期全局打开：AppInjectAgent.init 末尾的
   * hookClass(InstrumentationConstructorHook, Instrumentation.class) 必须"装钩即完整"
   * （LoadedApk.makeApplicationInner 的 AOT 代码里可能已内联 Instrumentation 构造器），
   * 变异步会让 launch 注入被静默绕过。线程级覆盖把影响面限制在插件回调这一次调用上。 */
  private static final ThreadLocal<Boolean> inlinePreventAsyncOverride = new ThreadLocal<>();

  /**
   * 在 body 执行期间强制走异步调用方发现（线程级；返回后恢复原状态，不影响其它线程）。
   * 用于插件生命周期回调这类"装钩必须快、允许稍后撤销装钩前已有内联副本"的路径。
   */
  public static void runWithAsyncInlinePrevent(Runnable body) {
    Boolean previous = inlinePreventAsyncOverride.get();
    inlinePreventAsyncOverride.set(Boolean.TRUE);
    try {
      body.run();
    } finally {
      if (previous == null)
        inlinePreventAsyncOverride.remove();
      else
        inlinePreventAsyncOverride.set(previous);
    }
  }

  /** 等异步发现队列排空（含正在处理的那一项） */
  public static void flushInlinePrevent() {
    long deadline = System.nanoTime() + 60L * 1000 * 1000 * 1000;
    while (inlinePreventPending.get() > 0 && System.nanoTime() < deadline) {
      try {
        Thread.sleep(5);
      } catch (InterruptedException ignore) {
      }
    }
  }

  /* 队列排空后线程自行退出，下次入队再起（preventMethodInlining 的 async 分支每次都会调本方法）。
   *
   * **线程不要起有辨识度的名字**：反检测（FLAG_ANTI_DETECTION）不管线程名，目标 app 用
   * Thread.getAllThreads()/getAllStackTraces() 或读 /proc/self/task/<tid>/comm 就能看见；
   * 框架其它地方（注入 worker 的 alb_worker、set_thread_name）也都刻意不设名字，这里保持一致：
   * 用默认的 Thread-N（和 ART 自己的命名混在一起）。也**不要**伪装成系统线程名 —— 同名重复
   * 本身就是异常特征。 */
  private static void ensureInlinePreventWorker() {
    if (inlinePreventWorker != null)
      return;
    synchronized (Albatross.class) {
      if (inlinePreventWorker != null)
        return;
      Thread worker = new Thread(Albatross::inlinePreventLoop);
      worker.setDaemon(true);
      worker.start();
      inlinePreventWorker = worker;
    }
  }

  private static void inlinePreventLoop() {
    while (true) {
      Member target;
      try {
        target = inlinePreventQueue.poll(inlinePreventIdleTimeoutMs,
            java.util.concurrent.TimeUnit.MILLISECONDS);
      } catch (InterruptedException ignore) {
        continue;
      }
      if (target == null) {
        /* 空闲超时：只有"队列空且没有在途项"时才退出，并把 worker 引用清掉（持锁，与 ensure 的
         * 双检配对），下一次入队会重新起一个。pending>0 说明还有在途项（理论上不会：poll 到 null
         * 且 pending>0 只可能是别的线程刚入队，那就继续循环去拿）。 */
        synchronized (Albatross.class) {
          if (inlinePreventPending.get() == 0 && inlinePreventQueue.isEmpty()) {
            inlinePreventWorker = null;
            return;
          }
        }
        continue;
      }
      try {
        InlinePreventReport report = new InlinePreventReport();
        long startNanos = System.nanoTime();
        discoverCallers(target, target, 0, report);
        drainToDecompile();
        Albatross.log("inline-prevent[async]: target=" + methodToString(target) + " found=" + report.found
            + " queued=" + report.queued + " classes=" + report.scannedClasses
            + " expanded=" + report.expandedCount
            + " ms=" + ((System.nanoTime() - startNanos) / 1000000));
      } catch (Throwable t) {
        Albatross.log("inline-prevent[async] fail: " + t, t);
      } finally {
        inlinePreventPending.decrementAndGet();
      }
    }
  }

  /** 把 toDecompileMethod 里排队的成员逐个 decompile（与 transactionEnd 里的排空同口径） */
  private static void drainToDecompile() {
    if (toDecompileMethod == null || toDecompileMethod.isEmpty())
      return;
    for (Member method : toDecompileMethod) {
      if (toDecompileMethod.remove(method)) {
        try {
          decompileMethod(method, false);
        } catch (Throwable ignore) {
        }
      }
    }
  }

  /**
   * 把"可能已经把 target 内联进去"的方法登记为待 decompile。装钩之后，已存在的内联副本只能在
   * 调用方那一侧消掉：ART 没有任何运行期 API 能撤销已经写进 AOT/JIT 代码里的内联
   * （Instrumentation::Deoptimize 只改目标方法自己的 entry，其栈遍历显式跳过 inlined frame；
   * DeoptimizeEverything 是进程级）。所以这里的发现范围直接决定 hook 的完整性。
   * <p>
   * 返回值 = {found, queued}。内联控制 bit 的具体含义见 ART 源码
   * （optimizing inliner）。
   */
  public static int[] preventMethodInlining(Member target) {
    /* init 完成前不做调用方发现：初始化期间的 hookClassInternal（Class / ClassLoader /
     * ActivityThread）也会走 backupAndHook，那里对 <32 code unit 的靶子就会调到这里；而此时
     * BaseDexClassLoaderH 的 FieldDef（pathList）还没绑定（按需读取处会据此跳过）、
     * toDecompileMethod 还是 null。
     * 实测在厂商 ROM（A14 realme / A15 小米）上让整个 init 抛 NPE → 后续 backup 全被跳过 →
     * currentPackageNameNative 之类的 native 变成 UnsatisfiedLinkError。 */
    if (!inlinePreventReady)
      return new int[]{0, 0};
    healDiscoveryHelpers();
    Boolean asyncOverride = inlinePreventAsyncOverride.get();
    if (asyncOverride != null ? asyncOverride : inline_prevent_async) {
      inlinePreventPending.incrementAndGet();
      inlinePreventQueue.add(target);
      ensureInlinePreventWorker();
      return new int[]{0, 0};
    }
    InlinePreventReport report = new InlinePreventReport();
    long startNanos = System.nanoTime();
    discoverCallers(target, target, 0, report);
    Albatross.log("inline-prevent: target=" + methodToString(target) + " found=" + report.found
        + " queued=" + report.queued + " classes=" + report.scannedClasses
        + " expanded=" + report.expandedCount
        + " ms=" + ((System.nanoTime() - startNanos) / 1000000)
        + " scope=" + (inline_prevent_scope == INLINE_PREVENT_SCOPE_FULL ? "full" : "loaded")
        + (inlinePreventSkip != null ? " skip=" + inlinePreventSkip : ""));
    return new int[]{report.found, report.queued};
  }

  /**
   * 调用方发现口径（对 target 自己与递归展开的调用方都适用）：
   * <ul>
   *   <li>声明类本身必扫（private 方法只可能被同 dex 的同类调用，扫它就够）</li>
   *   <li>非 private：再扫 app 侧的全部 dex。声明类是 app 类就扫它自己的 classloader；
   *       声明类是 boot（系统）类时 target 自己没有 loader，扫 classLoaderList 里注册过的
   *       所有 loader —— hook 系统方法（SystemClock、Activity 之类）时 app 侧的调用方全在
   *       这里，旧实现只扫声明类，app 侧一个都找不到</li>
   * </ul>
   */
  /**
   * 调用方发现链里的"镜像字段读取者"必须是解释执行的。
   *
   * <p>为什么：发现链要读 {@code BaseDexClassLoader.pathList}/{@code DexPathList.dexElements}/
   * {@code DexClass.dexCache} 这些**镜像字段**，它们的偏移是 init 时被改写成目标类的偏移的。
   * 如果这些方法自己是被 **AOT 编译**过的，{@code iget} 的偏移在 dex2oat 时就烤进了机器码，
   * 运行期改写对它无效 —— 会读到目标对象里**别的字段**（实测 {@code pathList} 读出来是一个
   * {@code java.util.HashMap}），调用方发现静默返回 0。JIT/解释器每次都读当前偏移，没这个问题。
   *
   * <p>踩坑点：光加 {@code @ExecutionMode(DISABLE_AOT)} 不够 —— 这条注解由 init 里的
   * {@code compileClassByAnnotation} 应用，而那时这些方法还没被调用过，entry 是
   * {@code ENTRY_RESOLUTION}；{@code compileMethod} 的 DISABLE_AOT 分支只处理
   * {@code ENTRY_AOT}，于是注解被静默丢弃，之后首次调用解析到 oat 代码就一直是 AOT
   * （实测 selfKind=8）。所以在入口显式检查 + decompile，一次就够（decompile 后 JIT 重编
   * 读的是当时的偏移，安全）。
   *
   * <p>这条只在"框架自己的类被 AOT 编译"的环境里触发：正常注入的 agent dex / 插件 dex 是
   * 运行期加载的，从来不走 dex2oat。
   */
  /**
   * 框架自己这坨类是不是被 AOT 编译了（embedded 用法 + {@code pm compile} 才会出现）。
   *
   * <p>为什么需要判：镜像类（{@code @FieldRef}）的字段偏移是 init 时改写的，AOT 代码里
   * {@code iget} 的偏移在 dex2oat 时就烤死了，运行期改写对它无效 —— 框架的 Java 层在这种
   * 环境里会大面积读错字段（实测 {@code getProfileFilePath()} 返回 null、
   * {@code BaseDexClassLoader.pathList} 读成一个 {@code HashMap}）。正常注入的 agent dex /
   * 插件 dex 是运行期加载的，不会 AOT，所以只有"把框架打进 APK 再 pm compile"这种自测形态
   * 会命中。依赖镜像字段的回归用例（例如 AOT 内联）应当据此 skip。
   */
  public static boolean isFrameworkAot() {
    try {
      return getMethodEntryKind(Albatross.class.getDeclaredMethod("discoverCallers", Member.class,
          Member.class, int.class, InlinePreventReport.class)) == ENTRY_AOT;
    } catch (Throwable error) {
      return false;
    }
  }

  private static volatile boolean discoveryHelpersHealed = false;

  private static void healDiscoveryHelpers() {
    if (discoveryHelpersHealed)
      return;
    discoveryHelpersHealed = true;
    try {
      Class<?> self = Albatross.class;
      Method inLoader = self.getDeclaredMethod("searchMethodCallerInLoader", Member.class,
          ClassLoader.class, MethodSearchCallback.class, InlinePreventReport.class);
      Method refsFor = self.getDeclaredMethod("refsFor", Member.class, Class.class,
          InlinePreventReport.class, int[].class);
      for (Method method : new Method[]{inLoader, refsFor}) {
        int kind = getMethodEntryKind(method);
        if (kind != ENTRY_AOT)
          continue;
        decompileMethod(method, false);
        Albatross.log("inline-prevent: discovery helper was AOT, decompiled: " + method.getName());
      }
    } catch (Throwable error) {
      Albatross.log("inline-prevent: healDiscoveryHelpers " + error);
    }
  }

  /** 调用方发现被静默跳过的原因（只记第一处）；打印在 inline-prevent 行里，排障用 */
  private static volatile String inlinePreventSkip = null;

  private static void noteInlinePreventSkip(String reason) {
    if (inlinePreventSkip != null)
      return;
    inlinePreventSkip = reason;
    Albatross.log("inline-prevent: skip " + reason);
  }

  private static void discoverCallers(Member callee, Member target, int depth, InlinePreventReport report) {
    /* 同一个 callee 在一次发现里只展开一次。addDecompileMethod 里的 toDecompileMethod 去重
     * 只挡住"已入队 decompile"的方法；解释态调用方不入队 → 从多个父节点被命中时会重复
     * 展开整条上游链（菱形/环），代价按分支因子相乘（见 InlinePreventReport.expanded）。 */
    if (!report.expanded.add(callee))
      return;
    report.expandedCount = report.expanded.size();
    MethodSearchCallback delegate = new MethodSearchCallback((m, i) -> {
      report.found++;
      addDecompileMethod(m, target, depth, report);
      return true;
    });
    searchMethodCallerNative(callee.getDeclaringClass(), callee, delegate, true, null);
    if (Modifier.isPrivate(callee.getModifiers()))
      return;
    if (inline_prevent_scope == INLINE_PREVENT_SCOPE_LOADED_ONLY) {
      searchMethodCallerInLoadedClasses(callee, delegate, true, SearchClassCallback.SCOPE_APPLICATION);
      return;
    }
    ClassLoader defineLoader = callee.getDeclaringClass().getClassLoader();
    if (defineLoader instanceof BaseDexClassLoader) {
      // app 类：扫它自己的 classloader（旧口径）。**不要**顺带全量扫其它注册 loader ——
      // 插件/测试会注册改造过的 dex（例如 PendingHookTest 的改名 dex），逐个 Class.forName
      // 会去加载它们（实测把整套 all 运行扫崩在 alreadyLoadedTarget）。
      searchMethodCallerInLoader(callee, defineLoader, delegate, report);
      // 同名类可能也存在于别的 loader（每个 loader 一份）；只探这一个类，不做全量扫
      String clzName = callee.getDeclaringClass().getName();
      synchronized (classLoaderList) {
        for (ClassLoader classLoader : classLoaderList) {
          if (classLoader == defineLoader || !(classLoader instanceof BaseDexClassLoader))
            continue;
          try {
            Class<?> other = Class.forName(clzName, false, classLoader);
            if (other != callee.getDeclaringClass())
              searchMethodCallerNative(other, callee, delegate, true, null);
          } catch (Throwable ignore) {
          }
          if (!delegate.carryOn)
            return;
        }
      }
      return;
    }
    // boot 类声明的方法：target 自己没有 classloader，调用方只可能在 app 侧。这里只扫
    // **应用自己的那个 loader**（agent 与被注入 app 同一个），不要把 classLoaderList 里所有
    // 注册过的 loader 都全量扫一遍 —— 插件/测试会注册自己改造过的 dex（PendingHookTest 的
    // 改名 dex、热修复/插件 dex），逐个 Class.forName 去加载它们会踩到不完整的 dex
    // （实测整套 all 运行会崩在那一两个用例上）。插件自己 DexClassLoader 里的调用方属于
    // 已知未覆盖，需要时用 setInlinePreventScope 或在自己的 loader 里手动调 preventMethodInlining。
    ClassLoader appLoader = applicationClassLoader();
    if (appLoader != null) {
      searchMethodCallerInLoader(callee, appLoader, delegate, report);
      return;
    }
    /* 拿不到 app loader：注入早期（launch 的 <pre-initialized>、attach 抢在
     * Application 创建之前）或 in-process JVM 之外。这里**跳过**调用方发现，只留一次日志。
     *
     * 不要退回 searchMethodCallerInLoadedClasses(…, SCOPE_APPLICATION)：实测在 host JVM
     * （host JVM）里 hook Activity 这类 boot 类方法时会卡死（主线程停在 futex；同一用例
     * 在拿到 app loader 的路径上能完整跑完）。
     * 也不要退回"扫 classLoaderList 里所有 loader"——上面注释里的崩溃就是这么来的。
     * 代价是这类 hook 少了"app 侧调用方"这一层发现（旧实现里退回 agent 自己的 loader，
     * 扫的是我们自己的 dex，本来也发现不到 app 调用方 ⇒ 实际覆盖不变）。
     */
    if (!noAppLoaderLogged) {
      noAppLoaderLogged = true;
      Albatross.log("inline prevent: app loader unavailable, skip caller discovery for "
          + callee + " (see applicationClassLoader)");
    }
  }

  /** 拿不到 app loader 时只记一次日志，别每个 hook 刷一行 */
  private static volatile boolean noAppLoaderLogged;

  /**
   * 应用自己的 classloader（Application 的 LoadedApk loader）；拿不到 Application 时
   * 退回**系统 ClassLoader**（JVM 按 {@code java.class.path} 建的 app 侧 loader），
   * 两者都拿不到才返回 null，由调用方走降级路径。
   *
   * <p>**不要**退回 {@code Albatross.class.getClassLoader()}：零 ClassLoader 装载
   * （Route A）下 agent 类 define 在既有 loader（app 进程默认 system CL），它**不是**
   * app loader —— 按 agent loader 猜 app loader 会让内联防护的"扫调用方"范围失准。
   *
   * <p>系统 ClassLoader 为什么可以当兜底：它就是"没有 ActivityThread 的 Java 宿主里
   * 承载应用代码的那个 loader"——libcore 的
   * {@code ClassLoader.createSystemClassLoader()} 按 {@code java.class.path} 建
   * PathClassLoader：
   * <ul>
   *   <li>在 native 进程里自建、classpath 指向 APK 的 JVM 里，它装着 APK 的类，
   *       是 boot 类目标缺失的那一半调用方发现范围；</li>
   *   <li>普通 app 进程里 {@code java.class.path} 未设置 → PathClassLoader(".")，
   *       dexElements 为空、扫描是 no-op（app 的 dex 在 LoadedApk loader 里，走上面
   *       第一个分支，不受影响）；</li>
   *   <li>system_server / app_process 程序（{@code CLASSPATH} 环境变量）里它装的正是
   *       services / 宿主自己的代码，即该进程的 app 侧。</li>
   * </ul>
   * 注入早期（Application 尚未创建）退回系统 loader 不会误扫 boot 侧：正常 app 进程里
   * 它是空路径（见上一条）。
   */
  private static ClassLoader applicationClassLoader() {
    try {
      Application application = currentApplication();
      if (application != null) {
        ClassLoader loader = application.getClassLoader();
        if (loader instanceof BaseDexClassLoader)
          return loader;
      }
    } catch (Throwable ignore) {
    }
    try {
      ClassLoader system = ClassLoader.getSystemClassLoader();
      if (system instanceof BaseDexClassLoader)
        return system;
    } catch (Throwable ignore) {
    }
    return null;
  }

  /**
   * 扫一个 classloader 的全部 dex。
   * <p>
   * 这里的代价直接决定装钩快慢：大 app（doubao 十万级类）上"逐类 Class.forName 再把每个类
   * 的字节码扫一遍"是**每个靶方法**都要付一次的，launch 期间在主线程装几十个钩会把 app agent
   * 的 init RPC 拖过 10s（表现为 launch 注入失败）。所以先用 {@link #callerClassesInDexNative}
   * 在 dex 数据上做一次预过滤（不加载任何类），只对"字节码里真的 invoke 了这个靶方法"的类做
   * Class.forName + 精扫 —— 代价从"类总数"降到"真正含调用点的类数"。
   * <p>
   * 预过滤不可用（旧库/异常）时退回逐类枚举，行为与之前一致。
   */
  @ExecutionMode(DISABLE_AOT | RECOMPILE_OPTIMIZED)
  private static void searchMethodCallerInLoader(Member callee, ClassLoader classLoader,
                                                 MethodSearchCallback delegate, InlinePreventReport report) {
    // FieldDef 在 init 的 hookClassInternal(BaseDexClassLoaderH) 里绑定；未就绪/绑定失败时为 null
    if (BaseDexClassLoaderH.pathList == null || DexPathList.dexElements == null
        || Element.dexFile == null) {
      noteInlinePreventSkip("loader-fielddef-null:" + classLoader.getClass().getName()
          + " pathListDef=" + (BaseDexClassLoaderH.pathList == null)
          + " dexElementsDef=" + (DexPathList.dexElements == null)
          + " elementDexFileDef=" + (Element.dexFile == null));
      return;
    }
    Object pathList = BaseDexClassLoaderH.pathList.get(classLoader);
    Object[] dexElements = pathList == null ? null : (Object[]) DexPathList.dexElements.get(pathList);
    if (dexElements == null) {
      // 读不到 dexElements（AOT 把镜像字段偏移烤进代码、或布局异常）时不要静默当空 loader；
      // 顺带记一下本方法自己的 entry kind，确认 DISABLE_AOT 有没有生效
      String selfKind = "?";
      try {
        selfKind = Integer.toString(getMethodEntryKind(Albatross.class.getDeclaredMethod(
            "searchMethodCallerInLoader", Member.class, ClassLoader.class,
            MethodSearchCallback.class, InlinePreventReport.class)));
      } catch (Throwable ignore) {
      }
      noteInlinePreventSkip("dex-elements-null:" + classLoader.getClass().getName()
          + " pathList=" + (pathList == null ? "null" : pathList.getClass().getName())
          + " selfKind=" + selfKind);
      return;
    }
    for (Object dexElement : dexElements) {
      if (!delegate.carryOn)
        return;
      DexFile d = Element.dexFile.get(dexElement);
      if (d == null)
        continue;
      long[] dexFiles = null;
      try {
        dexFiles = dexFilesOfNative(d);
      } catch (Throwable ignore) {
      }
      if (dexFiles == null || dexFiles.length == 0) {
        // 拿不到 cookie 结构（P 以前的 mCookie 布局 / 厂商改动）→ 退回逐类枚举
        searchMethodCallerInDexClasses(callee, classLoader, d, delegate, report);
        continue;
      }
      boolean fallback = false;
      for (long dexFile : dexFiles) {
        if (!delegate.carryOn)
          return;
        String[] callers = null;
        int[] refs = null;
        try {
          refs = refsForDex(callee, dexFile, report);
          if (refs.length == 0)
            continue;   // 这个 dex 里根本没有引用这个靶方法的 method ref
          callers = callerClassesInDexNative(callee, dexFile, refs);
        } catch (Throwable ignore) {
          callers = null;
        }
        if (callers == null) {
          fallback = true;
          break;
        }
        for (String descriptor : callers) {
          Class<?> clz;
          try {
            clz = Class.forName(descriptorToClassName(descriptor), false, classLoader);
          } catch (Throwable ignore) {
            continue;
          }
          report.scannedClasses++;
          // 类自己的 DexCache.dexFile 才是它被链接到的那份 DexFile（同一 element 的
          // 多个 dex 实例地址不同），精扫用的 ref 索引必须按它重算。
          // 拿到 null 表示"这个类所在那份 dex 里没有该靶方法的 method ref" ⇒ 它不可能含调用点，
          // **不能**拿预过滤那份 ref 去扫（索引口径不同，会误报别的调用点）。
          int[] classRefs = refsFor(callee, clz, report, refs);
          if (classRefs == null)
            continue;
          searchMethodCallerNative(clz, callee, delegate, true, classRefs);
          if (!delegate.carryOn)
            return;
        }
      }
      if (fallback)
        searchMethodCallerInDexClasses(callee, classLoader, d, delegate, report);
    }
  }

  /** (callee, dex) 的候选 method ref 索引，缓存在 report 里跨递归层复用 */
  private static int[] refsForDex(Member callee, long dexFile, InlinePreventReport report) {
    Map<Long, int[]> table = report.dexRefs.get(callee);
    if (table == null) {
      table = new HashMap<>();
      report.dexRefs.put(callee, table);
    }
    int[] refs = table.get(dexFile);
    if (refs == null) {
      refs = dexFileRefMethodsNative(callee, dexFile);
      table.put(dexFile, refs);
    }
    return refs;
  }

  /** dex 类描述符（Lqing/albatross/Foo;）→ Class.forName 需要的二进制名（qing.albatross.Foo） */
  private static String descriptorToClassName(String descriptor) {
    if (descriptor == null || descriptor.length() < 3)
      return descriptor;
    int end = descriptor.length();
    int start = 0;
    if (descriptor.charAt(0) == 'L' && descriptor.charAt(end - 1) == ';') {
      start = 1;
      end -= 1;
    }
    char[] chars = descriptor.toCharArray();
    for (int i = start; i < end; i++) {
      if (chars[i] == '/')
        chars[i] = '.';
    }
    return new String(chars, start, end - start);
  }

  /** 退回口径：枚举 dex 里的类名逐个加载再精扫（旧行为，预过滤不可用时才走）。 */
  private static void searchMethodCallerInDexClasses(Member callee, ClassLoader classLoader, DexFile dexFile,
                                                      MethodSearchCallback delegate, InlinePreventReport report) {
    try {
      Enumeration<String> dexEntries = dexFile.entries();
      while (dexEntries.hasMoreElements()) {
        String className = dexEntries.nextElement();
        Class<?> clz;
        try {
          clz = Class.forName(className, false, classLoader);
        } catch (Throwable ignore) {
          continue;
        }
        int[] refs = refsFor(callee, clz, report, null);
        if (refs == null)
          continue;
        report.scannedClasses++;
        searchMethodCallerNative(clz, callee, delegate, true, refs);
        if (!delegate.carryOn)
          return;
      }
    } catch (Throwable ignore) {
    }
  }

  /**
   * 某个类自己那份 DexFile 上、callee 的候选 method ref 索引（按 dex 缓存）。
   * <p>
   * 返回 null 表示"这份 dex 里没有该 method ref"（= 该类不可能含调用点，调用方应跳过）。
   * 只有**查不到类自己的 dex**时才退回 {@code fallbackIfLookupFails}（宁可多扫，不漏）。
   */
  private static int[] refsFor(Member callee, Class<?> clz, InlinePreventReport report,
                               int[] fallbackIfLookupFails) {
    Long dexFile;
    try {
      dexFile = DexCacheH.dexFileOf(ClassH.dexCache.get(clz));
    } catch (Throwable ignore) {
      return fallbackIfLookupFails;
    }
    if (dexFile == null)
      return fallbackIfLookupFails;
    int[] refs;
    try {
      refs = refsForDex(callee, dexFile, report);
    } catch (Throwable ignore) {
      return fallbackIfLookupFails;
    }
    return refs.length == 0 ? null : refs;
  }

  /**
   * 只扫已经加载的类（searchClass 走 ART 的 class table）。比 FULL 快得多，但 hook 装得早时
   * 大部分调用方类还没加载，会漏 —— 由 setInlinePreventScope 选择。
   */
  private static int searchMethodCallerInLoadedClasses(Member callee, MethodSearchCallback delegate, boolean pickFirst, int scope) {
    Map<Long, int[]> dexRefTable = new HashMap<>();
    searchClass((c, p) -> {
      int[] refs = dexRefTable.computeIfAbsent(p, x -> dexFileRefMethodsNative(callee, p));
      if (refs.length == 0)
        return SearchClassCallback.SKIP_CURRENT_DEX;
      searchMethodCallerNative(c, callee, delegate, pickFirst, refs);
      if (!delegate.carryOn)
        return SearchClassCallback.STOP;
      return SearchClassCallback.CONTINUE;
    }, scope);
    return delegate.count;
  }

  @Alias("backupAndHook")
  public static boolean backupAndHook(Member target, Method hook, Method backup, boolean check, boolean checkReturn, Set<Class<?>> dependencies, int targetExecMode, int hookerExecMode) throws AlbatrossException {
    if (initStatus > STATUS_INIT_OK)
      return false;
    if (target == null) {
      throw new IllegalArgumentException("null target method");
    }
    if (hook == null) {
      throw new IllegalArgumentException("null hook method");
    }
    Set<Class<?>> currentDependencies;
    if (dependencies == null) {
      currentDependencies = new HashSet<>();
    } else {
      currentDependencies = dependencies;
    }
    if (backup != null) {
      int modifiers = backup.getModifiers();
      if ((modifiers & Modifier.STATIC) == 0) {
        if ((modifiers & (Modifier.FINAL | Modifier.PRIVATE)) == 0)
          throw new VirtualCallBackupErr(backup);
      }
      if (hook != backup) {
        if ((modifiers & Modifier.NATIVE) == 0) {
          throw new NotNativeBackupErr(backup);
        }
        if (checkReturn)
          checkMethodReturn(currentDependencies, target, backup);
        if (check)
          checkCompatibleMethods(currentDependencies, target, backup, "Backup");
      }
    }
    if (checkReturn)
      checkMethodReturn(currentDependencies, target, hook);
    if (check)
      checkCompatibleMethods(null, target, hook, "Hook");
    int result = backupAndHookNative(target, hook, backup, targetExecMode, hookerExecMode);
    if (result == HookResult.HOOK_SUCCESS) {
      if (inline_max_code_units > 0) {
        int methodCodeSize = getMethodCodeSize(target);
        if (methodCodeSize != 0 && methodCodeSize < inline_max_code_units) {
          preventMethodInlining(target);
        }
      }
      return true;
    }
    if (result == HookResult.HOOK_FAIL) {
      throw new RuntimeException("Failed to hook " + target + " with " + hook);
    }
    log("already hook " + target + " with " + hook);
    return false;
  }

  public static void addDecompileMethod(Member m, Member target, int depth) {
    addDecompileMethod(m, target, depth, null);
  }

  private static void addDecompileMethod(Member m, Member target, int depth, InlinePreventReport report) {
    if (toDecompileMethod.contains(m))
      return;
    /* 只有**已编译**的调用方才可能有内联副本，也才值得 decompile：
     * Instrumentation::Deoptimize 每次都会做一遍全线程栈遍历，大 app 上成百上千个
     * 解释执行态的调用方逐个走一遍是纯浪费（它们本来就没有编译产物可撤）。
     * 注意仍然要继续向上递归 —— 解释执行的调用方自己没有副本，但**它的调用方**可能是
     * 编译态、可能把 target 内联进去了。
     */
    int entryKind = getMethodEntryKind(m);
    /* 只在"能证明没有编译产物"时跳过：解释器 / nterp / resolution stub。
     * **ENTRY_UNKNOWN 必须按"可能有编译产物"处理** —— MethodRecord 的分类依赖 Jit::jit_maps，
     * 而那张表只是 transactionBegin/End 时点的快照，之后新 JIT 出来的代码会落成 UNKNOWN。
     * 按"未编译"跳过就会漏掉真正带内联副本的调用方（实测 app32 全量里复现：found=26 但
     * queued=0，调用方仍是编译态、hook 被绕过）。 */
    boolean provablyInterpreted = entryKind == ENTRY_INTERPRETER
        || entryKind == ENTRY_INTERPRETER_NTERP || entryKind == ENTRY_RESOLUTION;
    if (!provablyInterpreted) {
      if (depth == 0)
        Albatross.log("try decompile:" + methodToString(m) + " for " + methodToString(target));
      else
        Albatross.log("[" + depth + "] decompile:" + methodToString(m));
      toDecompileMethod.add(m);
      if (report != null)
        report.queued++;
    }
    if (depth > 5)
      return;
    // 只有"自己也可能被内联进别人"的方法才值得继续往上找：ART 拒绝内联代码单元数
    // 超过 inline_max_code_units 的方法（= CompilerOptions::kDefaultInlineMaxCodeUnits）。
    int methodCodeSize = getMethodCodeSize(m);
    if (methodCodeSize > 0 && methodCodeSize < inline_max_code_units)
      discoverCallers(m, target, depth + 1, report);
  }


  public static boolean backup(Member target, Method backup) throws AlbatrossException {
    return backup(target, backup, true, true, null, DO_NOTHING, CURRENT);
  }

  @Alias("backup")
  public static boolean backup(Member target, Method backup, boolean check, boolean checkReturn, Set<Class<?>> dependencies, int execMode, int backupWay) throws AlbatrossException {
    if (initStatus > STATUS_INIT_OK)
      return false;
    if (target == null) {
      throw new IllegalArgumentException("null target method");
    }
    int modifiers = backup.getModifiers();
    if ((modifiers & Modifier.STATIC) == 0) {
      if ((modifiers & (Modifier.PRIVATE)) == 0)
        throw new VirtualCallBackupErr(backup);
    }
    if ((modifiers & Modifier.NATIVE) == 0) {
      throw new NotNativeBackupErr(backup);
    }
    Set<Class<?>> currentDependencies;
    if (dependencies != null) {
      currentDependencies = dependencies;
    } else {
      currentDependencies = new ArraySet<>();
    }
    if (checkReturn)
      checkMethodReturn(currentDependencies, target, backup);
    if (check)
      checkCompatibleMethods(currentDependencies, target, backup, "Backup");
    int result = backupNative(target, backup, execMode, backupWay);
    if (result == HookResult.HOOK_SUCCESS) {
      return true;
    }
    if (result == HookResult.HOOK_FAIL) {
      throw new RuntimeException("Failed to backup " + target + " to " + backup);
    }
    log("already backup " + target + " to " + backup);
    return false;
  }

  public static boolean backupField(Field target, Field backup) throws FieldException, AlbatrossErr {
    return backupField(new HashSet<>(), target, backup, null);
  }

  @Alias("backupField")
  private static boolean backupField(Set<Class<?>> dependencies, Field target, Field backup, Class<?> targetType) throws FieldException, AlbatrossErr {
    if (containsFlags(FLAG_FIELD_INVALID))
      return false;
    if (target == null) {
      throw new IllegalArgumentException("null target field");
    }
    boolean isStatic = Modifier.isStatic(backup.getModifiers());
    if (isStatic != Modifier.isStatic(target.getModifiers())) {
      throw FieldException.create(backup, target, FieldExceptionReason.WRONG_STATIC_FIELD);
    }
    if (isStatic && !containsFlags(FLAG_FIELD_BACKUP_STATIC)) {
      throw FieldException.create(backup, target, FieldExceptionReason.FIELD_BAN);
    }
    Class<?> type = backup.getType();
    if (targetType == null)
      targetType = target.getType();
    if (!type.isAssignableFrom(targetType)) {
      if (!checkTargetClass(dependencies, type, targetType))
        throw FieldException.create(backup, target, FieldExceptionReason.WRONG_TYPE);
    }
    if (isStatic && Build.VERSION.SDK_INT >= 37) {
      try {
        target.setAccessible(true);
        backup.setAccessible(true);
        Object v = target.get(null);
        backup.set(null, v);
        return true;
      } catch (IllegalAccessException e) {
        return false;
      }
    }
    int result = backupFieldNative(target, backup);
    if (result == HookResult.HOOK_SUCCESS)
      return true;
    if (result == HookResult.HOOK_FAIL) {
      throw new RuntimeException("Failed to backup " + target + " to " + backup);
    }
    log("already backup " + target + " to " + backup);
    return false;
  }

  static native long hookMethodNative(Member member, Object dispatcher, byte[] kinds, int returnType, int argOffset);

  static native void unHookMethodNative(long recordId);

  private synchronized static native int unhookNative(Member target, Method hook, Method backup);

  public static boolean unhookMethod(Member target, Method hook, Method backup) {
    Albatross.transactionBegin();
    int res = unhookNative(target, hook, backup);
    boolean success = res == 0;
    Albatross.transactionEnd(success);
    return success;
  }

  private synchronized static native int backupAndHookNative(Object target, Method hook, Method backup, int targetExecMode, int hookerExecMode);

  private static native int hookFunc(long handler, Method hook, Method backup, byte[] args, byte retType);

  private static native int backupFunc(long handler, Method backup, byte[] args, byte retType);

  public static native int getMethodHookCount(Member target);

  public static native int getMethodCodeSize(Member target);


  public static boolean hookInstruction(Member member, int dexPc, InstructionListener listener) {
    return hookInstruction(member, dexPc, dexPc, listener, DO_NOTHING);
  }

  public static boolean hookInstruction(Member member, int minDexPc, int maxDexPc, InstructionListener listener) {
    if (containsFlags(FLAG_NO_COMPILE) || (maxDexPc - minDexPc < 15) || getMethodCodeSize(member) < 25)
      return hookInstruction(member, minDexPc, maxDexPc, listener, DO_NOTHING);
    if (maxDexPc - minDexPc > 25) {
      return hookInstruction(member, minDexPc, maxDexPc, listener, NATIVE_CODE);
    }
    return hookInstruction(member, minDexPc, maxDexPc, listener, AOT);
  }

  public synchronized static void insHookInit() {
    if (!insIsMeasure) {
      insIsMeasure = true;
      try {
        measureLayoutNative(Albatross.class.getDeclaredMethod("insLayoutMeasure", int.class, int.class, int.class));
      } catch (Exception e) {
        Albatross.log("measure ins layout fail", e);
      }
    }
  }

  public static boolean hookInstruction(Member member, int minDexPc, int maxDexPc, InstructionListener listener, int compile) {
    if (listener.listenerId != 0)
      return false;
    if (Modifier.isStatic(member.getModifiers())) {
      ensureClassInitialized(member.getDeclaringClass());
    }
    if (!insIsMeasure)
      insHookInit();
    long listenerId = hookInstructionNative(member, minDexPc, maxDexPc, listener, listener.traceReturn);
    if (listenerId > 4096 || listenerId < 0) {
      listener.listenerId = listenerId;
      if (compile != DO_NOTHING) {
        compileClass(listener.getClass(), compile);
      }
      listener.setMember(member);
      int codeSize = getMethodCodeSize(member);
      if (codeSize < inline_max_code_units && codeSize > 0) {
        transactionBegin();
        preventMethodInlining(member);
        transactionEnd(true);
      }
      return true;
    }
    return false;
  }

  // 动态 hook 句柄缓存：同一方法只装一个 trampoline，多次 hook 聚合回调链
  private static final java.util.Map<Member, MethodCallHook> dynHookHandles =
      new java.util.concurrent.ConcurrentHashMap<>();

  /** 句柄卸载后从缓存表移除（由 MethodCallHook.unHook 回调）。 */
  static void onDynHookRemoved(MethodCallHook handle) {
    dynHookHandles.remove(handle.member, handle);
  }

  /**
   * 免签名动态 hook：对任意 {@link Method} 生效，回调通过 {@link MethodHookCallback} 的
   * beforeCall/afterCall 两段式完成，参数经 {@link qing.albatross.core.CallFrame} 读写，
   * 原方法可由框架自动执行或回调内 {@link CallFrame#invokeOriginal()} 主动调用（纯原始实现，
   * 不穿其它 hook 层）。返回句柄用于 {@link MethodCallHook#unHook()}；hook 失败返回 null。
   *
   * <p>同一方法多次 hook：native 仅安装一个 trampoline，解析只做一份，
   * 回调链聚合在返回的同一句柄上（before 正序、after 逆序）；重复传同一实例只生效一次。
   */
  public static MethodCallHook hookMethod(Member member, MethodHookCallback hook) {
    if (member == null || hook == null)
      throw new NullPointerException();
    if (Modifier.isStatic(member.getModifiers())) {
      ensureClassInitializedForVisibly(member.getDeclaringClass());
    }
    /*
     * 重试循环的由来：
     * MethodCallHook.unHook() 的末尾是"listenerId=0（句柄从此拒绝 addHook）→
     * onDynHookRemoved 从缓存表摘除"两条相邻语句 —— 句柄已死、但表里还挂着它，这个窗口存在。
     * unHook 是 synchronized(this) 的，缓存表却不受这把锁保护，所以任何"拿到句柄再 addHook"
     * 的地方都要按"句柄可能已死"处理，并由自己把死条目摘掉：
     *   * get 分支：addHook 抛 ISE（check-act 之间被卸载）→ 摘除后重新安装；
     *   * putIfAbsent 分支：prev 是别的线程先装好的句柄，我们拿到它时它可能刚好被 unHook。
     *     旧实现只兜了前者，prev.addHook 的 ISE 会直接逃到调用方（线程未捕获异常打死进程）；
     *     而且我们自己的 trampoline 已先 unHook 掉，这一次 hook 实际没挂上任何回调。
     * 两处都改为"条件摘除（remove(key, value)，不会误删别人新装的句柄）+ 重试整轮安装"，
     * 保证：要么返回一个活句柄，要么（native 安装失败时）返回 null；ISE 不再逃逸。
     * 循环有进展性：死条目被摘掉后表要么为空（下一次 putIfAbsent 必胜）、要么被活句柄占据
     * （走 get 分支 addHook 成功），不存在"同一死句柄反复挡路"的自旋。
     */
    for (; ; ) {
      MethodCallHook existing = dynHookHandles.get(member);
      if (existing != null) {
        try {
          existing.addHook(hook);
          return existing;
        } catch (IllegalStateException ignore) {
          // 与 unHook 竞态：句柄已失效但还没从表里摘掉。顺手条件摘除，
          // 否则下面的安装会在 putIfAbsent 里再次拿到这个死句柄、白白多装一次 trampoline。
          dynHookHandles.remove(member, existing);
        }
      }
      if (member instanceof Method) {
        try {
          ((Method) member).setAccessible(true);
        } catch (Throwable ignore) {
        }
      }
      MethodCallHook listener = new MethodCallHook(member);
      Class<?>[] types = listener.parameterTypes;
      byte[] kinds = new byte[types.length];
      for (int i = 0; i < types.length; i++) {
        kinds[i] = MethodCallHook.kindOf(types[i]);
      }
      Albatross.transactionBegin();
      long listenerId;
      try {
        listenerId = hookMethodNative(member, listener, kinds, listener.returnType.value,
            listener.argOffset);
      } finally {
        Albatross.transactionEnd(true);
      }
      if (listenerId == 0)
        return null;
      listener.listenerId = listenerId;
      listener.addHook(hook);
      MethodCallHook prev = dynHookHandles.putIfAbsent(member, listener);
      if (prev == null) {
        if (inline_max_code_units > 0) {
          int methodCodeSize = getMethodCodeSize(member);
          if (methodCodeSize != 0 && methodCodeSize < inline_max_code_units) {
            /* preventMethodInlining 只是把调用方入队，真正的 decompile 在 transactionEnd 里做。
             * 这里必须自己起一个事务把队列排空 —— 上面 hookMethodNative 的 transactionEnd 已经
             * 执行过了，若只调 preventMethodInlining，条目会一直躺在 toDecompileMethod 里等
             * 下一次别的 hook 安装，动态 hook 的内联防护实际上永远不生效。
             */
            Albatross.transactionBegin();
            try {
              preventMethodInlining(member);
            } finally {
              Albatross.transactionEnd(true);
            }
          }
        }
        return listener;
      }
      // 并发竞争：另一线程先装好 trampoline，丢弃自己的，复用已有句柄
      listener.unHook();
      try {
        prev.addHook(hook);
        return prev;
      } catch (IllegalStateException ignore) {
        // prev 在我们拿到它之后被并发 unHook（同一个 check-act 窗口）：这个回调没挂上。
        // 条件摘除后重试整轮安装 —— 不能把已死的句柄返回给调用方，也不能让 ISE 逃逸。
        dynHookHandles.remove(member, prev);
      }
    }
  }


  private synchronized static native int unBackupNative(Method backup, int backupWay);

  private synchronized static native int backupNative(Object target, Method backup, int execMode, int backupWay);

  public synchronized static native int backupFieldNative(Field target, Field backup);

  public synchronized static native int unBackupHookerFieldNative(Class<?> backupClass);


  private synchronized static native int setHookerAssignableNative(Class<?> hooker, Class<?> targetClass);

  private synchronized static native boolean isHookerAssignableNative(Class<?> hooker, Class<?> targetClass);

  public synchronized static native int decompileMethod(Member method, boolean disableJit);

  private static native int compileMethodNative(Member method, int execMode);

  public static boolean isCompiled(Method method) {
    return entryPointFromQuickCompiledCode(method) != 0;
  }

  /* getMethodEntryKind 的返回值，与 native 侧 EntryType 一一对应（art_method.h 的 enum EntryType） */
  public static final int ENTRY_INTERPRETER = 0;
  public static final int ENTRY_INTERPRETER_NTERP = 1;
  public static final int ENTRY_JNI = 2;
  public static final int ENTRY_RESOLUTION = 3;
  public static final int ENTRY_UNKNOWN = 4;
  public static final int ENTRY_TRAMPOLINE = 5;
  public static final int ENTRY_JNI_TRAMPOLINE = 6;
  public static final int ENTRY_JIT = 7;
  public static final int ENTRY_AOT = 8;

  /**
   * 方法当前入口的种类。内联防护的效果要能被断言：装钩前是 AOT/JIT、装钩后不再是，
   * 才说明调用方真的被 decompile 了。
   */
  public static int getMethodEntryKind(Member method) {
    return methodEntryKindNative(method);
  }

  /**
   * 编译期内联门槛（TryBuildAndInline / TryBuildAndInlineHelper / Sharpen*）的符号解析位图：
   * bit0 = TryBuildAndInline，bit1 = TryBuildAndInlineHelper，bit2 = SharpenInvokeStaticOrDirect，
   * bit3 = SharpenLoadMethod。0 = 一个都没解析到，JIT 侧门槛在这些版本上是死的，只剩
   * kAccCompileDontBother 兜底（内联控制 bit 语义见 ART optimizing inliner 源码）。
   */
  public static native int getJitInlineGate();

  private static native int methodEntryKindNative(Member method);

  public static native long entryPointFromQuickCompiledCode(Member method);

  public static native long entryPointAddress(Member member);

  public static int compileClass(Class<?> clazz, int compileOption) {
    if (compileOption != ExecutionOption.DECOMPILE && containsFlags(FLAG_NO_COMPILE))
      return 0;
    return compileClassNative(clazz, compileOption);
  }

  public static int compileClassByAnnotation(Class<?> clazz, int compileOption) {
    if (containsFlags(FLAG_NO_COMPILE))
      return 0;
    Method[] methods = clazz.getDeclaredMethods();
    ExecutionMode runMode;
    int r = 0;
    for (Method method : methods) {
      if ((runMode = method.getAnnotation(ExecutionMode.class)) != null) {
        if (setMethodExecMode(method, runMode.value()))
          r += 1;
      } else if (compileOption != DO_NOTHING) {
        if (setMethodExecMode(method, compileOption))
          r += 1;
      }
    }
    return r;
  }

  private static native int compileClassNative(Class<?> clazz, int execMode);

  public static boolean compileMethod(Member method) {
    return setMethodExecMode(method, NATIVE_CODE);
  }

  public static boolean setMethodExecMode(Member method, int execMode) {
    if (containsFlags(FLAG_NO_COMPILE) && execMode != DISABLE_AOT)
      return false;
    int compileResult = compileMethodNative(method, execMode);
    if (compileResult == 0)
      return true;
    return false;
  }

  public static boolean loadLibrary(String library) {
    return loadLibrary(library, 0);
  }

  public static final int FLAG_INIT_CLASS = 0x1;
  public static final int FLAG_DEBUG = 0x2;
  public static final int FLAG_LOADER_FROM_CALLER = 0x4;
  public static final int FLAG_DISABLE_JIT = 0x8;
  public static final int FLAG_SUSPEND_VM = 0x10;
  public static final int FLAG_NO_COMPILE = 0x20;


  public static final int FLAG_FIELD_BACKUP_INSTANCE = 0x40;
  public static final int FLAG_FIELD_BACKUP_STATIC = 0x80;
  public static final int FLAG_FIELD_BACKUP_BAN = 0x100;
  public static final int FLAG_FIELD_DISABLED = 0x200;
  public static final int FLAG_FIELD_INVALID = FLAG_FIELD_BACKUP_BAN | FLAG_FIELD_DISABLED;

  public static final int FLAG_DISABLE_LOG = 0x400;
  public static final int FLAG_INJECT = 0x800;
  public static final int FLAG_INIT_RPC = 0x1000;
  public static final int FLAG_CALL_CHAIN = 0x2000;
  public static final int FLAG_ANTI_DETECTION = 0x4000;
  public static final int FLAG_INTERPRETER = 0x8000;
  static boolean insIsMeasure = false;

  private static int runtimeFlags = 0;

  private static boolean checkMinSupportedSdk() {
    if (Build.VERSION.SDK_INT < MIN_SUPPORTED_SDK) {
      initStatus |= STATUS_INIT_FAIL | FLAG_FIELD_BACKUP_BAN;
      initStatus &= ~STATUS_NOT_INIT;
      log("Albatross requires Android 8.0 (API " + MIN_SUPPORTED_SDK + ")+, current SDK=" + Build.VERSION.SDK_INT);
      return false;
    }
    return true;
  }

  public static boolean loadLibrary(String library, int loadFlags) {
    if ((initStatus & STATUS_INIT_OK) != STATUS_INIT_OK) {
      if (!checkMinSupportedSdk()) {
        return false;
      }
      if ((loadFlags & FLAG_DEBUG) != 0) {
        Debug.waitForDebugger();
      }
      try {
        getRuntimeISA();
      } catch (Throwable e) {
        System.setProperty(INIT_FLAGS_KEY, loadFlags + "");
        System.setProperty(CORE_CLASS_KEY, Albatross.class.getName().replace('.', '/'));
        System.loadLibrary(library);
        getRuntimeISA();
      }
      return init(loadFlags);
    }
    return true;
  }

  /** {@link #dispatchPluginEntry} 的返回码：入口不存在（纯 Java 插件）或返回 0。 */
  public static final int PLUGIN_ENTRY_OK = 0;
  /** 已加载副本里找不到该 so（不算失败：插件可能只有 JNI 部分）。 */
  public static final int PLUGIN_ENTRY_NOT_LOADED = 1;
  /** 参数为空。 */
  public static final int PLUGIN_ENTRY_ARG_ERR = 2;

  /**
   * 把 AlbatrossApi 表分发给插件 so（plugin_lib 通道）。插件 {@code System.loadLibrary}
   * 成功后由 {@code AlbatrossPlugin.load} 调用；so 可选导出
   * {@code int albatross_plugin_entry(const AlbatrossApi *api, void *server)}，入口签名
   * 与宿主 {@code load_lib} 完全相同。
   *
   * <p>实现按“已加载副本”解析（/proc/self/maps + ELF），不会二次 dlopen：插件 so 在
   * app 的 classloader namespace，从框架库 namespace 再 dlopen 会得到第二份副本。
   *
   * @param libPath        插件 so 的完整路径（或 maps 路径的子串，如 libfoo.so）
   * @param entrySymbol    入口符号名，默认 {@code albatross_plugin_entry}
   * @return 0 = 成功或无入口；1 = 没找到已加载的 so；2 = 参数为空；&lt;0 = 入口拒绝，
   *         绝对值是入口返回码（如 ALB_API_ERR_VERSION=2 → -2）
   */
  public static native int dispatchPluginEntry(String libPath, String entrySymbol);

  /**
   * W^X 模式开关（默认关闭），包装 C 侧 {@code AlbatrossSetWxorxMode}：给"禁 RWX 的
   * seccomp 目标"用，打开后入口只写单字补丁、不再请求 W|X 组合权限。
   *
   * <p>必须显式声明、第一次装 hook 之前调用；不要用"试一次 mprotect(RWX)"探测能力
   * （minijail 的动作是 SIGSYS，一探即死）。返回 0 表示成功。
   */
  public static native int setWxorxMode(boolean enable);

  private native static boolean ensureClassInitializedNative(Class<?> clz);

  private native static void banInstance(Class<?> clz);

  @Alias("ensureClassInitialized")
  public static boolean ensureClassInitialized(Class<?> clazz) {
    try {
      Class.forName(clazz.getName(), true, clazz.getClassLoader());
      return true;
    } catch (Throwable ignored) {
    }
    return false;
  }

  @Alias("ensureClassInitializedForVisibly")
  private static boolean ensureClassInitializedForVisibly(Class<?> clazz) {
    try {
      Class.forName(clazz.getName(), true, clazz.getClassLoader());
      try {
        Constructor<?>[] declaredMethods = clazz.getDeclaredConstructors();
        if (declaredMethods.length > 0) {
          declaredMethods[0].newInstance();
        } else {
          clazz.getDeclaredMethods()[0].invoke(Albatross.class);
        }
      } catch (Throwable ignore) {
      }
      return ensureClassInitializedNative(clazz);
    } catch (Throwable ignored) {
    }
    return false;
  }

  public static boolean containsFlags(int flags) {
    return (runtimeFlags & flags) != 0;
  }


  public static boolean isFieldEnable() {
    return !containsFlags(FLAG_FIELD_INVALID);
  }


  @TargetClass(targetExec = DO_NOTHING)
  private static class $Image {

    @ByName("ensureClassInitialized")
    static StaticMethodDef<Boolean> ensureClassInitialized;

    @ByName("ensureClassInitializedForVisibly")
    static StaticMethodDef<Boolean> ensureClassInitializedForVisibly;


    @ByName("appendLoader")
    static StaticMethodDef<Boolean> appendLoader;

    @ByName("checkMethodReturn")
    static StaticMethodDef<Set<?>> checkMethodReturn;

    @ByName("onClassInit")
    static StaticMethodDef<Boolean> onClassInit;
    @ByName("getCallerClass")
    static StaticMethodDef<Class<?>> getCallerClass;

    // 备份槽定位注解：改 native 槽名必须同步这里（漏改 → init 后 UnsatisfiedLinkError）。
    // 备份槽与 override 的关系：见本文件 ActivityThreadIdentityH 的注释
    @ByName("currentApplicationNative")
    static StaticMethodDef<Application> currentApplication;

    @ByName("currentPackageNameNative")
    static StaticMethodDef<String> currentPackageName;

    @ByName("currentProcessNameNative")
    static StaticMethodDef<String> currentProcessName;

    @ByName("backup")
    static StaticMethodDef<Boolean> backup;

    @ByName("backupAndHook")
    static StaticMethodDef<Boolean> backupAndHook;

    @ByName("hookClassInternal")
    static StaticMethodDef<Integer> hookClassInternal;

    @ByName("backupField")
    static StaticMethodDef<Boolean> backupField;
  }

  @TargetClass(targetExec = DO_NOTHING)
  private static class InstructionListenerH {
    @ByName("onEnter")
    static VoidMethodDef onEnter;
    @ByName("onReturn")
    static VoidMethodDef onReturn;

    @ByName("onReturnPrim")
    static VoidMethodDef onReturnPrim;
  }

  /**
   * .registers 4
   * .param p0, "a" # I
   * .param p1, "b" # I
   * .param p2, "c" # I
   * 00008cb4: 1300 0c00               0000: const/16            v0, 0xc
   * 00008cb8: 0f00                    0002: return              v0
   */


  private static int insLayoutMeasure(int a, int b, int c) {
    return 12;
  }

  private static int initResult;

  /* 内联防护的代码单元阈值，必须 >= ART 编译器的内联上限，否则"可能被内联进调用方"的靶方法
   * 完全不受保护。ART 的 CompilerOptions::kDefaultInlineMaxCodeUnits 在 A7/A10/A14/A15/A17
   * 上都是 32（各树 art/compiler/driver/compiler_options.h），且 JIT 也显式用这个值
   * （art/compiler/jit/jit_compiler.cc: SetInlineMaxCodeUnits(kDefaultInlineMaxCodeUnits)）。
   * 历史值 6（app agent 里改成 20）比 32 小，7~32（agent 档 21~32）代码单元的靶方法是防护空洞。
   * 0 = 关闭防护（测试拿它当"未防护"对照）。 */
  private static int inline_max_code_units = 32;
  private static Set<Member> toDecompileMethod;

  /* 调用方发现范围：FULL 枚举 classloader 的全部 dex（含尚未加载的类），装钩时为每个类做一次
   * Class.forName(initialize=false)，大 app 上明显变慢；LOADED_ONLY 只扫已加载的类，快但会漏掉
   * hook 装得早时还没加载的调用方（AOT 场景主要的漏点）。 */
  public static final int INLINE_PREVENT_SCOPE_FULL = 0;
  public static final int INLINE_PREVENT_SCOPE_LOADED_ONLY = 1;
  private static int inline_prevent_scope = INLINE_PREVENT_SCOPE_FULL;
  /* init 完成前不做调用方发现（原因见 preventMethodInlining 的注释） */
  private static volatile boolean inlinePreventReady;

  public static void setInlineMaxCodeUnits(int n) {
    inline_max_code_units = n;
  }

  public static int getInlineMaxCodeUnits() {
    return inline_max_code_units;
  }

  public static void setInlinePreventScope(int scope) {
    inline_prevent_scope = scope;
  }

  static final Map<ClassLoader, List<Class<?>>> hookers = new HashMap<>();

  @SuppressLint({"BlockedPrivateApi", "SoonBlockedPrivateApi"})
  public static boolean init(int flags) {
    if ((initStatus & (STATUS_INIT_OK | STATUS_INIT_FAIL)) != 0) {
      return (initStatus & STATUS_INIT_OK) != 0;
    }
    if (!checkMinSupportedSdk()) {
      return false;
    }
    runtimeFlags = flags;
    try {
      if (containsFlags(FLAG_DEBUG)) {
        Debug.waitForDebugger();
      }
      Method initNativeMethod = Albatross.class.getDeclaredMethod("initMethodNative", Method.class, Method.class, int.class, Class.class);
      initResult = initMethodNative(initNativeMethod, Albatross.class.getDeclaredMethod("initFieldOffsetNative", Field.class, Field.class, int.class, Class.class),
          flags, Albatross.class);
      /* Class::Init 刚跑完（Class.dexCache 的偏移可用）：把 agent dex 的
       * DexCache.location 补上——它必须在装载期之后、收集窗口之前完成，见
       * syncDexCacheLocations 的说明。失败只影响外观，不影响装载。 */
      syncDexCacheLocations();
      if (InitResultFlag.INIT_OK.isSet(initResult)) {
        int sdkInt = Build.VERSION.SDK_INT;
        registerToStringMethod(SafeToString.class, SafeToString.class.getDeclaredMethod("safeToString", Object.class));
        initStatus |= STATUS_INIT_OK;
        initStatus &= ~(STATUS_INIT_FAIL | STATUS_NOT_INIT);
        if ((flags & FLAG_INIT_CLASS) != 0) {
          initClass = true;
        }
        if ((flags & FLAG_LOADER_FROM_CALLER) != 0) {
          loaderFromCaller = true;
        }
        // 并发集合：addToVisit 可能在任意线程（ReflectUtils/automator）被调用，
        // 与 transactionEnd 的 clear 并发时普通 HashSet 会损坏
        toVisitedClass = java.util.concurrent.ConcurrentHashMap.newKeySet();
        initField();
        if (hookClassInternal($Image.class, Albatross.class.getClassLoader(), Albatross.class, null) == 0) {
          Albatross.log("should keep annotation info:" + $Image.class.getDeclaredField("ensureClassInitialized").getAnnotation(ByName.class)
              + ":" + Albatross.class.getDeclaredMethod("ensureClassInitialized", Class.class).getAnnotation(Alias.class));
          initStatus |= STATUS_INIT_FAIL;
          return false;
        }
        hookClassInternal(InstructionListenerH.class, Albatross.class.getClassLoader(), InstructionListener.class, null);
        Method ensureClassInitialized = $Image.ensureClassInitialized.method;
        if (InitResultFlag.REPLACE_ENSURE_CLASS_INIT.isSet(initResult)) {
          Method ensureClassInitializedVisibly = $Image.ensureClassInitializedForVisibly.method;
          replace(ensureClassInitialized, ensureClassInitializedVisibly);
          ensureClassInitialized = ensureClassInitializedVisibly;
        }
        transactionBegin(false);
        try {
          hookClassInternal(ClassH.class, Class.class.getClassLoader(), Class.class, Albatross.class);
          Class<?> targetClass = Albatross.class;
          Class<?> targetClass2 = $Image.class;
          int r = measureClassLayout(targetClass, ClassH.dexClassDefIndex.get(targetClass), ClassH.dexTypeIndex.get(targetClass), ClassH.classSize.get(targetClass), ClassH.objectSize.get(targetClass),
              targetClass2, ClassH.dexClassDefIndex.get(targetClass2), ClassH.dexTypeIndex.get(targetClass2), ClassH.classSize.get(targetClass2), ClassH.objectSize.get(targetClass2));
          if (r == 0) {
            unhookClassInternal(ClassH.class, Class.class.getClassLoader(), Class.class);
            log("measure class layout fail");
          } else {
            hookClassInternal(BaseDexClassLoaderH.class, BaseDexClassLoader.class.getClassLoader(), BaseDexClassLoader.class, null);
          }
          /* ClassH/DexCacheH 的 FieldDef 刚在 hookClassInternal 里绑定，现在才
           * 能反射写 DexCache.location（隐藏字段在绑定前 getDeclaredField 拿不到）。 */
          syncDexCacheLocations();
          ensureClassInitialized(MethodStubs.class);
          // 最后一个参数携带 MethodCallHook：改名构建里它的简单名也被映射，native 只能
          // 从 Class 对象拿名字（旧的 registerFrameworkClasses 入口已合并到这里）。
          // 老 Java 在同一位置传 DynMethodStubs，native 用 nDispatchRootV 成员探针跳过。
          registerMethodNative(ensureClassInitialized, $Image.onClassInit.method,
              $Image.appendLoader.method, $Image.checkMethodReturn.method, InstructionListenerH.onEnter.method,
              InstructionListenerH.onReturn.method, InstructionListenerH.onReturnPrim.method, MethodStubs.class,
              MethodCallHook.class);
          registerSearchCallback(SearchCallback.class.getDeclaredMethod("match", Object.class, int.class),
              FieldCallback.class.getDeclaredMethod("match", Member.class, int.class, int.class),
              SearchClassCallback.class.getDeclaredMethod("match", Class.class, long.class));
          if (sdkInt > 28 && sdkInt < 35) {
            Class<?> Reflection = Class.forName("sun.reflect.Reflection");
            addToVisit(Reflection);
            Albatross.backup(Reflection.getDeclaredMethod("getCallerClass"), $Image.getCallerClass.method, false, false, null, AOT | DISABLE_JIT, CURRENT);
          } else {
            Class<?> VMStack = Class.forName("dalvik.system.VMStack");
            addToVisit(VMStack);
            Albatross.backup(VMStack.getDeclaredMethod("getStackClass1"), $Image.getCallerClass.method, false, false, null, AOT | DISABLE_JIT, CURRENT);
          }
          Class<?> ActivityThread = Class.forName("android.app.ActivityThread");
          addToVisit(ActivityThread);
          Albatross.backup(ActivityThread.getDeclaredMethod("currentApplication"), $Image.currentApplication.method, false, false, null, AOT | DISABLE_JIT, CURRENT);
          Albatross.backup(ActivityThread.getDeclaredMethod("currentPackageName"), $Image.currentPackageName.method, false, false, null, AOT | DISABLE_JIT, CURRENT);
          Albatross.backup(ActivityThread.getDeclaredMethod("currentProcessName"), $Image.currentProcessName.method, false, false, null, AOT | DISABLE_JIT, CURRENT);
          defaultHookerBackupExecMode = INTERPRETER;
          if (Debug.isDebuggerConnected() || containsFlags(FLAG_NO_COMPILE)) {
            runtimeFlags |= FLAG_NO_COMPILE;
            if (sdkInt <= 25) {
              disableFieldBackup();
            }
            defaultHookerExecMode = DO_NOTHING;
            defaultTargetExecMode = DO_NOTHING;
          } else {
            if (InitResultFlag.JIT_SUPPORTED.isSet(initResult)) {
              defaultHookerExecMode = JIT_OPTIMIZED;
              defaultTargetExecMode = JIT_OPTIMIZED;
            } else {
              runtimeFlags |= FLAG_NO_COMPILE;
            }
            if (InitResultFlag.AOT_SUPPORTED.isSet(initResult)) {
              defaultHookerExecMode |= AOT;
              defaultTargetExecMode |= AOT;
            }
            if (sdkInt <= 25) {
              disableFieldBackup();
            } else {
              if (InitResultFlag.BACKUP_CALL_JIT.isSet(initResult))
                defaultHookerBackupExecMode = RECOMPILE_OPTIMIZED;
            }
          }
          if (!containsFlags(FLAG_NO_COMPILE)) {
            if (compileMethod($Image.backup.method)) {
              compileMethod($Image.backupAndHook.method);
              compileMethod($Image.hookClassInternal.method);
              compileMethod($Image.backupField.method);
            }
          }
          if (containsFlags(FLAG_DISABLE_LOG)) {
            runtimeFlags &= ~FLAG_DISABLE_LOG;
            disableLog();
          }
          if (containsFlags(FLAG_INTERPRETER | FLAG_DISABLE_JIT)) {
            disableCompile();
          }
          //pending 登记跨线程读写（native 类初始化回调在初始化线程/并发等待线程上进来，Java 调用方随时登记/取消）
          pendingMap = new java.util.concurrent.ConcurrentHashMap<>();
          pendingActivating = java.util.Collections.newSetFromMap(
              new java.util.concurrent.ConcurrentHashMap<String, Boolean>());
          initClassLoader();
          Albatross.hookClassInternal(ActivityThreadH.class, ActivityThread.getClassLoader(), ActivityThread, null);
        } finally {
          //must init there
          // 并发集合：hook 安装路径（preventMethodInlining → addDecompileMethod）
          // 在事务外往里加，transactionEnd 遍历期间集合不是静止的
          toDecompileMethod = java.util.concurrent.ConcurrentHashMap.newKeySet();
          transactionEnd(true);
        }
//        SafeToString.safeToString(null);
//        compileClass(SafeToString.class, NATIVE_CODE);
        compileClassByAnnotation(Albatross.class, DO_NOTHING);
//        if (AppMetaInfo.packageName == null && (flags & FLAG_INJECT) == 0) {
//          Application app = Albatross.currentApplication();
//          if (app != null) {
//            AppMetaInfo.fetchFromContext(app);
//          }
//        }
        // init 到此为止框架自身的布局/convert/toDecompileMethod 都就绪，之后的装钩才做调用方发现
        inlinePreventReady = true;
        return true;
      } else {
        initStatus |= STATUS_INIT_FAIL | FLAG_FIELD_BACKUP_BAN;
      }
    } catch (Exception e) {
      Albatross.log("Albatross init:" + e, e);
    }
    return false;
  }

  public static String supportFeatures() {
    StringBuilder builder = new StringBuilder(64);
    if (InitResultFlag.JIT_SUPPORTED.isSet(initResult)) {
      builder.append("jit,");
    }
    if (InitResultFlag.AOT_SUPPORTED.isSet(initResult)) {
      builder.append("aot,");
    }
    if (InitResultFlag.BACKUP_CALL_JIT.isSet(initResult)) {
      builder.append("jit_backupCall,");
    }
    if (InitResultFlag.INS_ENABLE.isSet(initResult)) {
      builder.append("instruction,");
    }
    if (builder.length() > 0) {
      return builder.substring(0, builder.length() - 1);
    }
    return "";
  }

  private static void initClassLoader() throws AlbatrossException {
    syncClassLoader();
    hookClassInternal(ClassLoaderHook.class, ClassLoader.class.getClassLoader(), ClassLoader.class, null);
  }

  public static void log(String msg) {
    Log.i(TAG, msg);
  }

  public static void log(String msg, Throwable tr) {
    Log.e(TAG, msg, tr);
  }

  public static HookRecord putHook(HashMap<Object, HookRecord> hookRecord, Member target, Method hook, boolean isBackup, int targetExecMode, int hookerExecMode) throws AlbatrossException {
    HookRecord hookMethod;
    if ((hookMethod = hookRecord.get(target)) == null) {
      hookMethod = new HookRecord();
      hookMethod.target = target;
      hookRecord.put(target, hookMethod);
      if (isBackup)
        hookMethod.backup = hook;
      if (targetExecMode != CLASS_ALREADY_HOOK)
        hookMethod.targetExec = targetExecMode;
      else
        hookMethod.targetExec = DEFAULT_OPTION;
    } else {
      if (isBackup) {
        if (hookMethod.backup != null)
          throw new RepetitiveBackupErr(hook);
        hookMethod.backup = hook;
      }
      if (targetExecMode != CLASS_ALREADY_HOOK)
        hookMethod.targetExec = targetExecMode;
    }
    hookMethod.hook = hook;
    hookMethod.hookerExec = hookerExecMode;
    return hookMethod;
  }

  private static HookRecord putBackup(HashMap<Object, HookRecord> hookRecord, Member target, Method backup, int targetExecMode) throws AlbatrossException {
    HookRecord hookMethod;
    if (hookRecord.containsKey(target)) {
      hookMethod = hookRecord.get(target);
    } else {
      hookMethod = new HookRecord();
      hookMethod.target = target;
      hookRecord.put(target, hookMethod);
    }
    if (hookMethod.backup != null)
      throw new RepetitiveBackupErr(hookMethod.backup);
    hookMethod.backup = backup;
    hookMethod.targetExec = targetExecMode;
    return hookMethod;
  }

  private static BackupRecord putMirrorBackup(List<BackupRecord> records, Member target, Method backup, int targetExecMode, byte hookWay) {
    BackupRecord backupRecord = new BackupRecord();
    backupRecord.target = target;
    backupRecord.backup = backup;
    backupRecord.targetExec = targetExecMode;
    backupRecord.backupWay = hookWay;
    records.add(backupRecord);
    return backupRecord;
  }


  private static String getSplitValue(String split, String name) {
    int index = name.indexOf(split);
    return index > 0 ? name.substring(0, index) : name;
  }

  private static Class<?> getTargetClass(Class<?> targetClass, String[] className, Class<?> defaultClass, ClassLoader loader) throws ClassNotFoundException {
    if (targetClass != null && targetClass != Albatross.class && targetClass != TargetClass.class)
      return targetClass;
    if (className.length > 0) {
      /* 按名字解析取的是"classLoaderList 里第一个能解析出该名字的 loader"。同一进程里若有同名类的
       * 多份拷贝（典型：app APK 自带一份 qing.albatross.*），会装到错的那份上——日志照样打
       * "Hooked"，插件/agent 实际调的方法一点没变。能写 Class 引用时不要用 className。
       */
      if (loader != null)
        targetClass = findClass(className, loader);
      else
        targetClass = Albatross.findClass(className);
      if (targetClass != null) {
        if (initClass)
          return Class.forName(targetClass.getName(), initClass, targetClass.getClassLoader());
        addToVisit(targetClass);
        return targetClass;
      }
      throw new ClassNotFoundException(className[0]);
    }
    if (defaultClass == TargetClass.class)
      return TargetClass.class;
    if (defaultClass == null || defaultClass == Albatross.class)
      return null;
    if (initClass)
      Class.forName(defaultClass.getName(), true, loader);
    return defaultClass;
  }

  @Alias("getCallerClass")
  public native static Class<?> getCallerClass();

  public native static int getThreadTid(Thread thread);

  public static native int getTid();


  public synchronized static void disableLog() {
    if (!containsFlags(FLAG_DISABLE_LOG)) {
      runtimeFlags |= FLAG_DISABLE_LOG;
      try {
        disableMethod(Albatross.class.getDeclaredMethod("log", String.class), false);
        disableMethod(Albatross.class.getDeclaredMethod("log", String.class, Throwable.class), false);
      } catch (NoSuchMethodException e) {
        Albatross.log("disableLog", e);
      }
    }
  }

  public synchronized static void resetLogger(Method infoLogger, Method errLogger) {
    transactionBegin();
    try {
      backupAndHook(Albatross.class.getDeclaredMethod("log", String.class), infoLogger, null);
      backupAndHook(Albatross.class.getDeclaredMethod("log", String.class, Throwable.class), errLogger, null);
      transactionEnd(true);
    } catch (Throwable e) {
      transactionEnd(false);
      Albatross.log("resetLogger", e);
    }
  }


  public static boolean disableMethod(Method method) {
    return disableMethod(method, false);
  }

  public static native boolean disableMethod(Method method, boolean throwException);


  public static int hookClass() {
    Class<?> caller = getCallerClass();
    try {
      return hookClass(caller);
    } catch (AlbatrossErr e) {
      Albatross.log("hook class:" + caller.getName() + " fail", e);
      return REDUNDANT_ELEMENT;
    }
  }

  public static int hookClass(Class<?> hooker) throws AlbatrossErr {
    if (loaderFromCaller) {
      Class<?> caller = getCallerClass();
      ClassLoader loader = caller.getClassLoader();
      return hookClass(hooker, loader, null, null);
    } else {
      return hookClass(hooker, null, null, null);
    }
  }

  public static int hookClass(Class<?> hooker, Class<?> defaultClass) throws AlbatrossErr {
    return hookClass(hooker, defaultClass.getClassLoader(), defaultClass, null);
  }

  public static int hookObject(Class<?> hooker, Object instance) throws AlbatrossErr {
    Class<?> defaultClass = instance.getClass();
    return hookClass(hooker, defaultClass.getClassLoader(), defaultClass, instance);
  }

  public static int hookClass(Class<?> hooker, ClassLoader loader, Class<?> defaultClass, Object instance) throws AlbatrossErr {
    transactionBegin();
    boolean doTask = false;
    int res;
    try {
      res = hookClassInternal(hooker, loader, defaultClass, instance);
      doTask = true;
    } finally {
      transactionEnd(doTask);
    }
    return res;
  }

  public static int unhookClass(Class<?> hooker, ClassLoader loader, Class<?> defaultClass) throws AlbatrossErr {
    transactionBegin();
    boolean doTask = false;
    int res;
    try {
      res = unhookClassInternal(hooker, loader, defaultClass);
      if (res >= 0) {
        if (markUnhooked(hooker))
          unregisterHooker(hooker);
      }
      doTask = true;
    } finally {
      transactionEnd(doTask);
    }
    return res;
  }

  public static int unhookClass(Class<?> hooker) throws AlbatrossErr {
    return unhookClass(hooker, null, null);
  }

  public static int unhookClass(Class<?> hooker, Class<?> defaultClass) throws AlbatrossErr {
    return unhookClass(hooker, defaultClass.getClassLoader(), defaultClass);
  }

  public static void unloadDex(ClassLoader dexClassLoader) {
    List<Class<?>> dexHookers;
    synchronized (hookers) {
      dexHookers = hookers.remove(dexClassLoader);
    }
    unloadClassesInternal(dexHookers);
  }

  /**
   * 按**类**卸钩（零 ClassLoader 装载专用）。
   *
   * <p>零 loader（Route A）下 agent 与所有插件共用目标进程里既有的那个 loader
   * （app 进程默认 system CL），所以不能再按 loader 卸 —— {@link #unloadDex(ClassLoader)}
   * 会把框架自己的 hooker 和所有插件一起卸掉。插件卸载只传"这个插件 dex 定义过的类"
   * （native 侧 define 时登记的类名清单）。
   */
  public static void unloadClasses(java.util.Collection<Class<?>> classes) {
    if (classes == null || classes.isEmpty())
      return;
    unloadClassesInternal(new java.util.ArrayList<>(classes));
  }

  private static void unloadClassesInternal(List<Class<?>> dexHookers) {
    if (dexHookers != null && !dexHookers.isEmpty()) {
      Albatross.transactionBegin();
      for (Class<?> c : dexHookers) {
        try {
          int res = unhookClassInternal(c, null, null);
          /* 零 loader 下插件 reload 复用**同一个 Class**：不在这里清 native 的
           * ALBATROSS_CLASS_HOOK 标志，插件重新 load() 时 hookClass(hooker) 会被
           * markHooked 挡成 CLASS_ALREADY_HOOK —— 卸钩成功却再也装不回去（静默丢钩）。
           * 公开的 unhookClass() 一直这么做，这里是它漏掉的一步。 */
          if (res >= 0) {
            if (markUnhooked(c))
              unregisterHooker(c);
          }
        } catch (AlbatrossErr ignore) {
        } catch (Throwable e) {
          Albatross.log("unhook class " + c + " err", e);
        }
      }
      Albatross.transactionEnd(true);
    }
  }


  private static Class<?>[] getArgumentTypes(Set<Class<?>> dependencies, Annotation[][] paramAnnotations, Class<?> targetClass, Class<?>[] mParameterTypes, ClassLoader loader, boolean targetStatic, boolean isHookStatic) throws ClassNotFoundException, FindMethodException, AlbatrossErr {
    Class<?>[] argTypes;
    CheckParameterTypesResult result;
    {
      result = checkParameterTypes(dependencies, mParameterTypes, paramAnnotations, loader);
      if (targetStatic == isHookStatic) {
        argTypes = mParameterTypes;
      } else if (targetStatic) {
        argTypes = new Class[mParameterTypes.length + 1];
        argTypes[0] = targetClass;
        System.arraycopy(mParameterTypes, 0, argTypes, 1, mParameterTypes.length);
        if (result != null) {
          result.offset = -1;
        }
      } else { //hook method is static Todo:check first argument
        Class<?> thisClass = mParameterTypes[0];
        if (!thisClass.isAssignableFrom(targetClass))
          checkTargetClass(dependencies, thisClass, targetClass);
        argTypes = Arrays.copyOfRange(mParameterTypes, 1, mParameterTypes.length);
        if (result != null) {
          result.offset = 1;
        }
      }
    }
    if (result != null) {
      throw new FindMethodException(argTypes, result);
    }
    return argTypes;
  }

  public static CheckParameterTypesResult checkParameterTypes(Set<Class<?>> dependencies, Class<?>[] mParameterTypes, Annotation[][] paramAnnotations, ClassLoader loader) throws ClassNotFoundException, AlbatrossErr {
    Class<?>[] mParameterSubTypes = null;
    Class<?>[] hookerClasses = null;
    byte[] primMatch = null;
    for (int i = 0; i < mParameterTypes.length; i++) {
      Class<?> clz = mParameterTypes[i];
      TargetClass parameterTarget = clz.getAnnotation(TargetClass.class);
      if (parameterTarget != null) {
        Class<?> realClz = getTargetClassFromAnnotation(parameterTarget, loader);
        if (realClz == null)
          throw new ClassNotFoundException(parameterTarget.className()[0]);
        else if (realClz == TargetClass.class) {
          if (mParameterSubTypes == null)
            mParameterSubTypes = new Class<?>[mParameterTypes.length];
          mParameterSubTypes[i] = Object.class;
          if (hookerClasses == null)
            hookerClasses = new Class<?>[mParameterTypes.length];
          hookerClasses[i] = clz;
        } else {
          mParameterTypes[i] = realClz;
          if (dependencies != null) {
            if (addAssignableHooker(clz, realClz))
              dependencies.add(clz);
          }
        }
      } else if (paramAnnotations != null) {
        Annotation[] annotations = paramAnnotations[i];
        for (Annotation annotation : annotations) {
          if (annotation instanceof ParamInfo) {
            String[] className = ((ParamInfo) annotation).value();
            Class<?> paramClass = Albatross.findClass(className);
            if (paramClass == null) {
              throw new ClassNotFoundException(className[0]);
            }
            if (!clz.isAssignableFrom(paramClass)) {
              throw new RuntimeException(String.format("params type %s is not assignable from %s", clz.getName(), paramClass.getName()));
            }
            mParameterTypes[i] = paramClass;
            break;
          } else if (annotation instanceof FuzzyMatch) {
            if (mParameterSubTypes == null)
              mParameterSubTypes = new Class<?>[mParameterTypes.length];
            mParameterSubTypes[i] = clz;
            byte size = ReflectUtils.getPrimSize(clz);
            if (size != 0) {
              if (primMatch == null)
                primMatch = new byte[mParameterTypes.length];
              primMatch[i] = size;
            }
          }
        }
      }
    }
    if (mParameterSubTypes == null)
      return null;
    CheckParameterTypesResult result = new CheckParameterTypesResult();
    result.mParameterSubTypes = mParameterSubTypes;
    result.hookerClasses = hookerClasses;
    result.primMatch = primMatch;
    return result;
  }

  private static Class<?> getTargetClassFromAnnotation(TargetClass targetClass, ClassLoader loader) {
    if (loader == null) {
      String[] className = targetClass.className();
      if (className.length > 0) {
        Class<?> clz = findClass(className);
        if (clz != null) {
          if (!initClass)
            return clz;
          try {
            return Class.forName(clz.getName(), initClass, clz.getClassLoader());
          } catch (Exception e) {
            return clz;
          }
        }
        return null;
      }
      return targetClass.value();
    } else {
      try {
        return getTargetClass(null, targetClass.className(), targetClass.value(), loader);
      } catch (ClassNotFoundException e) {
        return null;
      }
    }
  }

  public static void disableHooks() {
    initStatus |= STATUS_DISABLED;
  }

  public static void disableFieldBackup() {
    runtimeFlags |= FLAG_FIELD_DISABLED;
  }

  public static void enableHooks() {
    initStatus &= ~STATUS_DISABLED;
  }

  private static int defaultHookerExecMode = DO_NOTHING;
  private static int defaultHookerBackupExecMode = DO_NOTHING;
  private static int defaultTargetExecMode = DO_NOTHING;

  public static void setExecConfiguration(int targetExecMode, int hookerExecMode) {
    if (containsFlags(FLAG_NO_COMPILE))
      defaultHookerBackupExecMode = INTERPRETER;
    else
      defaultHookerBackupExecMode = RECOMPILE_OPTIMIZED;
    defaultTargetExecMode = targetExecMode;
    defaultHookerExecMode = hookerExecMode;
  }

  public static void disableCompileBackupCall() {
    defaultHookerBackupExecMode = INTERPRETER;
  }

  public static void disableCompile() {
    runtimeFlags |= FLAG_NO_COMPILE;
    defaultHookerExecMode = INTERPRETER;
    defaultTargetExecMode = INTERPRETER;
    defaultHookerBackupExecMode = INTERPRETER;
  }

  public static void setExecConfiguration(int targetExecMode, int hookerExecMode, int hookerBackupExec) {
    defaultTargetExecMode = targetExecMode;
    defaultHookerExecMode = hookerExecMode;
    defaultHookerBackupExecMode = hookerBackupExec | DECOMPILE;
  }

  enum HookAction {
    HOOK_METHOD(0), BACKUP_METHOD(1), HOOK_CONSTRUCTOR(2), BACKUP_CONSTRUCTOR(3);
    final int v;

    HookAction(int v) {
      this.v = v;
    }
  }

  private static void registerHooker(Class<?> hooker) {
    ClassLoader loader = hooker.getClassLoader();
    synchronized (hookers) {
      List<Class<?>> classLoaderHookers = hookers.computeIfAbsent(loader, k -> new ArrayList<>());
      classLoaderHookers.add(hooker);
    }
  }

  private static void unregisterHooker(Class<?> hooker) {
    ClassLoader loader = hooker.getClassLoader();
    synchronized (hookers) {
      List<Class<?>> classLoaderHookers = hookers.get(loader);
      if (classLoaderHookers != null) {
        classLoaderHookers.remove(hooker);
      }
    }
  }

  @Alias("hookClassInternal")
  private static int hookClassInternal(Class<?> hooker, ClassLoader loader, Class<?> defaultClass, Object instance) throws AlbatrossErr {
    if (initStatus > STATUS_INIT_OK) {
      return 0;
    }
    if (!markHooked(hooker)) {
      if (defaultClass == null || (!pendingMap.containsKey(defaultClass.getName())))
        return CLASS_ALREADY_HOOK;
    }
    registerHooker(hooker);
    HashMap<Object, HookRecord> hookRecord = new HashMap<>();
    List<BackupRecord> backupRecords = new ArrayList<>();
    try {
      if (!isHookerAssignableNative(hooker, null))
        ensureClassInitialized(hooker);
    } catch (Exception e) {
      throw new RuntimeException("init hook class fail", e);
    }
    int hookerDefaultExecOption = defaultHookerExecMode;
    int hookerBackupDefaultExecOption = defaultHookerBackupExecMode;
    int targetDefaultExecOption = defaultTargetExecMode;
    int targetClassExecOption = DO_NOTHING;
    boolean isDebug = Debug.isDebuggerConnected();
    TargetClass targetClassAnno = hooker.getAnnotation(TargetClass.class);
    boolean isMirror = true;
    if (targetClassAnno != null) {
      isMirror = targetClassAnno.image();
      if (!isDebug) {
        int hookerExecOption = targetClassAnno.hookerExec();
        int targetExecOption = targetClassAnno.targetExec();
        int hookerBackupExecOption = targetClassAnno.hookerBackupExec();
        targetClassExecOption = targetClassAnno.targetClassExec();
        if (hookerExecOption != DEFAULT_OPTION) {
          hookerDefaultExecOption = hookerExecOption;
        }
        if (targetExecOption != DEFAULT_OPTION) {
          targetDefaultExecOption = targetExecOption;
        }
        if (hookerBackupExecOption != DEFAULT_OPTION) {
          hookerBackupDefaultExecOption = hookerBackupExecOption;
        }
      }
    }
    if (defaultClass == null) {
      if (targetClassAnno != null) {
        defaultClass = getTargetClassFromAnnotation(targetClassAnno, loader);
        if (defaultClass != TargetClass.class) {
          if (defaultClass != null) {
            if (loader == null)
              loader = defaultClass.getClassLoader();
          } else if (targetClassAnno.pendingHook()) {
            String[] classNames = targetClassAnno.className();
            for (String className : classNames) {
              addPendingHook(className, hooker);
            }
            return 0;
          } else if (targetClassAnno.required()) {
            throw new RequiredClassErr(targetClassAnno);
          }
        } else {
          defaultClass = null;
        }
      }
    } else {
      if (loader == null) {
        loader = defaultClass.getClassLoader();
      }
    }
    if (defaultClass != null) {
//      if (defaultClass.isInterface())
//        throw new HookInterfaceErr(defaultClass);
      if (!(defaultClass.getClassLoader() instanceof BaseDexClassLoader)) {
        addToVisit(defaultClass);
      } else if (targetClassAnno == null) {
        isMirror = hooker != defaultClass;
        if (isMirror) {
          Class<?> superclass = hooker.getSuperclass();
          if (superclass != null && superclass != Object.class) {
            if (defaultClass != null)
              if (ReflectUtils.isInstanceOf(hooker, defaultClass))
                isMirror = false;
            if (isMirror) {
              throw new MirrorExtendErr(hooker);
            }
          }
        }
      }
    }
    if (isMirror) {
      banInstance(hooker);
    }
    int runModeAnnotationCount = 0;
    int successCount = 0;
    Field[] fields = hooker.getDeclaredFields();
    Set<Class<?>> dependencies = new HashSet<>();
    Map<String, Object> slotMap = new HashMap<>();
    boolean fieldEnable = !containsFlags(FLAG_FIELD_INVALID);
    boolean staticEnable = containsFlags(FLAG_FIELD_BACKUP_STATIC);
    for (Field field : fields) {
      boolean isStatic = Modifier.isStatic(field.getModifiers());
      if (fieldEnable) {
        FieldRef fieldRef = field.getAnnotation(FieldRef.class);
        if (fieldRef != null /*|| !isStatic*/) {
          if (isStatic && !staticEnable)
            continue;
          try {
            Class<?> targetClass;
            targetClass = getTargetClass(fieldRef.targetClass(), fieldRef.className(), defaultClass, loader);
            Field targetField;
            int option = fieldRef.option();
            if ((option & DefOption.VIRTUAL) == 0) {
              try {
                targetField = targetClass.getDeclaredField(field.getName());
              } catch (NoSuchFieldException e) {
                targetField = ReflectUtils.findDeclaredField(targetClass, fieldRef.value());
              }
            } else {
              try {
                targetField = ReflectUtils.findField(targetClass, field.getName());
              } catch (NoSuchFieldException e) {
                targetField = ReflectUtils.findField(targetClass, fieldRef.value());
              }
            }
            Class<?> targetType;
            if ((option & DefOption.INSTANCE) == 0) {
              targetType = null;
            } else {
              Object fieldValue;
              targetField.setAccessible(true);
              try {
                if (isStatic) {
                  fieldValue = targetField.get(null);
                } else {
                  if (instance == null) {
                    throw new RequiredInstanceErr(targetField);
                  }
                  fieldValue = targetField.get(instance);
                }
              } catch (IllegalAccessException e) {
                fieldValue = null;
              }
              if (fieldValue != null)
                targetType = fieldValue.getClass();
              else
                targetType = null;
            }
            if (backupField(dependencies, targetField, field, targetType)) {
              successCount += 1;
              hookerDefaultExecOption &= ~AOT;
              hookerDefaultExecOption |= INTERPRETER;
              log("Field " + targetField);
            }
          } catch (NoSuchFieldException | FieldException e) {
            if (fieldRef.required())
              throw new RequiredFieldErr(fieldRef);
            log("fail get field", e);
          } catch (ClassNotFoundException e) {
            log("fail get field target class", e);
          }
          continue;
        }
      }
//      if (defaultClass == null)
//        continue;
      Class<?> type = field.getType();
      if (!isStatic) {
        if (field.getAnnotation(FieldRef.class) == null) {
          if (isMirror)
            throw new RedundantFieldErr(field);
          continue;
        }
      } else if (type == Class.class) {
        if (field.getName().equals("Class")) {
          field.setAccessible(true);
          try {
            field.set(null, defaultClass);
            successCount += 1;
          } catch (IllegalAccessException e) {
            log("fail set class value:" + field, e);
          }
        }
        continue;
      }
      FieldConfig fieldConfig = fieldClsMap.get(type);
      if (fieldConfig != null) {
        try {
          field.setAccessible(true);
          Constructor<? extends ReflectionBase> constructor = fieldConfig.constructor;
          if (!fieldConfig.needClz) {
            if (defaultClass == null)
              continue;
            Field targetField = ReflectUtils.findField(defaultClass, field.getName());
            Class<?> expectClass = fieldConfig.clz;
            Class<?> targetFieldType = targetField.getType();
            if (expectClass != null) {
              if (expectClass != targetFieldType) {
                log(String.format("wrong filed %s type,expect %s get %s", field.getName(), expectClass.getName(), targetFieldType.getName()));
                continue;
              }
            } else {
              expectClass = ReflectionBase.getFieldGenericType(field);
              if (instance != null || Modifier.isStatic(targetField.getModifiers())) {
                TargetClass fieldTarget = expectClass.getAnnotation(TargetClass.class);
                if (fieldTarget != null) {
                  Class<?> t = getTargetClassFromAnnotation(fieldTarget, loader);
                  if (t == null || t == TargetClass.class) {
                    targetField.setAccessible(true);
                    Object fieldValue = targetField.get(instance);
                    if (fieldValue != null)
                      targetFieldType = fieldValue.getClass();
                  }
                }
              }
              if (expectClass != null) {
                if (!expectClass.isAssignableFrom(targetFieldType)) {
                  if (!checkTargetClass(dependencies, expectClass, targetFieldType)) {
                    log(String.format("wrong filed %s type,expect %s get %s", field.getName(), expectClass.getName(), targetFieldType.getName()));
                    continue;
                  }
                }
              }
            }
            targetField.setAccessible(true);
            ReflectionBase newFieldDef = constructor.newInstance(targetField);
            field.set(null, newFieldDef);
            // 与 @FieldRef 分支的 "Field <targetField>" 对齐：绑定成功留一行，便于定位
            // "镜像字段是哪个没绑上"（AOT 下镜像字段偏移会被烤进机器码）
            log("FieldDef " + field + " -> " + targetField);
          } else {
            ArgumentTypeSlot argumentTypeSlot = field.getAnnotation(ArgumentTypeSlot.class);
            if (argumentTypeSlot != null) {
              String slotName = argumentTypeSlot.value();
              if (slotName.isEmpty())
                slotName = field.getName();
              slotMap.put(slotName, new Object[]{field, fieldConfig});
              continue;
            }
            ReflectionBase newFieldDef = constructor.newInstance(dependencies, defaultClass, field);
            Class<?> expectClass = ReflectionBase.getFieldGenericType(field);
            if (expectClass == null)
              expectClass = newFieldDef.getExpectType();
            if (expectClass != null && expectClass != Object.class) {
              Class<?> realType = newFieldDef.getRealType();
              if (realType.isPrimitive() && !expectClass.isPrimitive()) {
                realType = primBoxMap.get(realType);
              }
              if ((!expectClass.isAssignableFrom(realType))) {
                if (!checkTargetClass(dependencies, expectClass, realType)) {
                  log(String.format("wrong filed %s type,expect %s get %s", field.getName(), expectClass.getName(), realType.getName()));
                  continue;
                }
              }
            }
            field.set(null, newFieldDef);
          }
          successCount += 1;
        } catch (Exception e) {
          Albatross.log("Reflection", e);
        }
      }
    }
    boolean checkArgument = false;
    String methodName;
    MethodHookBackup hookBackup;
    StaticMethodHook staticMethodHook;
    MethodHook methodHook;
    StaticMethodHookBackup staticMethodHookBackup;
    ConstructorHook constructorHook;
    ConstructorHookBackup constructorHookBackup;
    MethodBackup methodBackup;
    StaticMethodBackup staticMethodBackup;
    ConstructorBackup constructorBackup;
    String hookTriggerFieldName = "";
    boolean needBackup = false;
    String[] aliases = null;
    int sdk = Build.VERSION.SDK_INT;
    int hookerExec = hookerDefaultExecOption;
    boolean methodRequired;
    byte methodOption;
    byte callWay = CURRENT;
    for (Method m : hooker.getDeclaredMethods()) {
      Annotation[] annotations = m.getAnnotations();
      if (annotations.length == 0) {
        if (!Modifier.isStatic(m.getModifiers()))
          if (isMirror)
            throw new RedundantMethodErr(m);
        continue;
      }
      byte minSdk;
      byte maxSdk;
      int minAppVersion;
      int maxAppVersion;
      int currentAppVersion = AppMetaInfo.versionCode;
      boolean targetStatic;
      Class<?> targetClass;
      String[] className;
      String[] classNameArgs;
      HookAction hookWay;
      ByName methodMarkAlias;
      int targetExec = CLASS_ALREADY_HOOK;
      if ((hookBackup = m.getAnnotation(MethodHookBackup.class)) != null) {
        targetStatic = hookBackup.isStatic();
        className = hookBackup.className();
        classNameArgs = hookBackup.value();
        needBackup = true;
        targetClass = hookBackup.targetClass();
        aliases = hookBackup.name();
        hookWay = HookAction.HOOK_METHOD;
        hookerExec = hookBackup.hookerExec();
        targetExec = hookBackup.targetExec();
        methodRequired = hookBackup.required();
        methodOption = hookBackup.option();
        minSdk = hookBackup.minSdk();
        maxSdk = hookBackup.maxSdk();
        callWay = hookBackup.callWay();
        hookTriggerFieldName = hookBackup.triggerFieldName();
        int versionCode = hookBackup.appVersion();
        if (versionCode != 0) {
          minAppVersion = maxAppVersion = versionCode;
        } else {
          minAppVersion = hookBackup.minAppVersion();
          maxAppVersion = hookBackup.maxAppVersion();
        }
      } else if ((methodHook = m.getAnnotation(MethodHook.class)) != null) {
        targetStatic = methodHook.isStatic();
        targetClass = methodHook.targetClass();
        classNameArgs = methodHook.value();
        hookerExec = methodHook.hookerExec();
        if ((methodBackup = m.getAnnotation(MethodBackup.class)) != null) {
          needBackup = true;
          targetExec = methodBackup.targetExec();
          callWay = methodBackup.callWay();
        } else
          needBackup = false;
        aliases = methodHook.name();
        className = methodHook.className();
        hookWay = HookAction.HOOK_METHOD;
        methodRequired = methodHook.required();
        methodOption = methodHook.option();
        minSdk = methodHook.minSdk();
        maxSdk = methodHook.maxSdk();
        hookTriggerFieldName = methodHook.triggerFieldName();
        int versionCode = methodHook.appVersion();
        if (versionCode != 0) {
          minAppVersion = maxAppVersion = versionCode;
        } else {
          minAppVersion = methodHook.minAppVersion();
          maxAppVersion = methodHook.maxAppVersion();
        }
      } else if ((staticMethodHook = m.getAnnotation(StaticMethodHook.class)) != null) {
        targetStatic = true;
        targetClass = staticMethodHook.targetClass();
        classNameArgs = staticMethodHook.value();
        hookerExec = staticMethodHook.hookerExec();
        if ((staticMethodBackup = m.getAnnotation(StaticMethodBackup.class)) != null) {
          targetExec = staticMethodBackup.targetExec();
          needBackup = true;
          callWay = staticMethodBackup.callWay();
        } else
          needBackup = false;
        className = staticMethodHook.className();
        aliases = staticMethodHook.name();
        hookWay = HookAction.HOOK_METHOD;
        methodRequired = staticMethodHook.required();
        methodOption = staticMethodHook.option();
        minSdk = staticMethodHook.minSdk();
        maxSdk = staticMethodHook.maxSdk();
        hookTriggerFieldName = staticMethodHook.triggerFieldName();
        int versionCode = staticMethodHook.appVersion();
        if (versionCode != 0) {
          minAppVersion = maxAppVersion = versionCode;
        } else {
          minAppVersion = staticMethodHook.minAppVersion();
          maxAppVersion = staticMethodHook.maxAppVersion();
        }
      } else if ((staticMethodHookBackup = m.getAnnotation(StaticMethodHookBackup.class)) != null) {
        targetStatic = true;
        targetClass = staticMethodHookBackup.targetClass();
        classNameArgs = staticMethodHookBackup.value();
        needBackup = true;
        aliases = staticMethodHookBackup.name();
        hookWay = HookAction.HOOK_METHOD;
        className = staticMethodHookBackup.className();
        hookerExec = staticMethodHookBackup.hookerExec();
        targetExec = staticMethodHookBackup.targetExec();
        methodRequired = staticMethodHookBackup.required();
        methodOption = staticMethodHookBackup.option();
        minSdk = staticMethodHookBackup.minSdk();
        maxSdk = staticMethodHookBackup.maxSdk();
        callWay = staticMethodHookBackup.callWay();
        hookTriggerFieldName = staticMethodHookBackup.triggerFieldName();
        int versionCode = staticMethodHookBackup.appVersion();
        if (versionCode != 0) {
          minAppVersion = maxAppVersion = versionCode;
        } else {
          minAppVersion = staticMethodHookBackup.minAppVersion();
          maxAppVersion = staticMethodHookBackup.maxAppVersion();
        }
      } else if ((constructorHook = m.getAnnotation(ConstructorHook.class)) != null) {
        hookWay = HookAction.HOOK_CONSTRUCTOR;
        targetStatic = false;
        targetClass = constructorHook.targetClass();
        classNameArgs = constructorHook.value();
        hookerExec = constructorHook.hookerExec();
        if ((constructorBackup = m.getAnnotation(ConstructorBackup.class)) != null) {
          targetExec = constructorBackup.targetExec();
          needBackup = true;
          callWay = constructorBackup.callWay();
        } else
          needBackup = false;
        className = constructorHook.className();
        methodRequired = constructorHook.required();
        methodOption = constructorHook.option();
        minSdk = constructorHook.minSdk();
        maxSdk = constructorHook.maxSdk();
        hookTriggerFieldName = constructorHook.triggerFieldName();
        int versionCode = constructorHook.appVersion();
        if (versionCode != 0) {
          minAppVersion = maxAppVersion = versionCode;
        } else {
          minAppVersion = constructorHook.minAppVersion();
          maxAppVersion = constructorHook.maxAppVersion();
        }
      } else if ((constructorHookBackup = m.getAnnotation(ConstructorHookBackup.class)) != null) {
        hookWay = HookAction.HOOK_CONSTRUCTOR;
        targetClass = constructorHookBackup.targetClass();
        classNameArgs = constructorHookBackup.value();
        className = constructorHookBackup.className();
        needBackup = true;
        targetStatic = false;
        hookerExec = constructorHookBackup.hookerExec();
        targetExec = constructorHookBackup.targetExec();
        methodRequired = constructorHookBackup.required();
        methodOption = constructorHookBackup.option();
        minSdk = constructorHookBackup.minSdk();
        maxSdk = constructorHookBackup.maxSdk();
        callWay = constructorHookBackup.callWay();
        hookTriggerFieldName = constructorHookBackup.triggerFieldName();
        int versionCode = constructorHookBackup.appVersion();
        if (versionCode != 0) {
          minAppVersion = maxAppVersion = versionCode;
        } else {
          minAppVersion = constructorHookBackup.minAppVersion();
          maxAppVersion = constructorHookBackup.maxAppVersion();
        }
      } else if ((methodBackup = m.getAnnotation(MethodBackup.class)) != null) {
        targetStatic = methodBackup.isStatic();
        targetClass = methodBackup.targetClass();
        className = methodBackup.className();
        classNameArgs = methodBackup.value();
        hookWay = HookAction.BACKUP_METHOD;
        aliases = methodBackup.name();
        targetExec = methodBackup.targetExec();
        methodRequired = methodBackup.required();
        methodOption = methodBackup.option();
        minSdk = methodBackup.minSdk();
        maxSdk = methodBackup.maxSdk();
        callWay = methodBackup.callWay();
        hookTriggerFieldName = methodBackup.triggerFieldName();
        int versionCode = methodBackup.appVersion();
        if (versionCode != 0) {
          minAppVersion = maxAppVersion = versionCode;
        } else {
          minAppVersion = methodBackup.minAppVersion();
          maxAppVersion = methodBackup.maxAppVersion();
        }
      } else if ((staticMethodBackup = m.getAnnotation(StaticMethodBackup.class)) != null) {
        targetStatic = true;
        targetClass = staticMethodBackup.targetClass();
        className = staticMethodBackup.className();
        classNameArgs = staticMethodBackup.value();
        aliases = staticMethodBackup.name();
        hookWay = HookAction.BACKUP_METHOD;
        targetExec = staticMethodBackup.targetExec();
        methodRequired = staticMethodBackup.required();
        methodOption = staticMethodBackup.option();
        minSdk = staticMethodBackup.minSdk();
        maxSdk = staticMethodBackup.maxSdk();
        callWay = staticMethodBackup.callWay();
        hookTriggerFieldName = staticMethodBackup.triggerFieldName();
        int versionCode = staticMethodBackup.appVersion();
        if (versionCode != 0) {
          minAppVersion = maxAppVersion = versionCode;
        } else {
          minAppVersion = staticMethodBackup.minAppVersion();
          maxAppVersion = staticMethodBackup.maxAppVersion();
        }
      } else if ((constructorBackup = m.getAnnotation(ConstructorBackup.class)) != null) {
        targetClass = constructorBackup.targetClass();
        classNameArgs = constructorBackup.value();
        className = constructorBackup.className();
        hookWay = HookAction.BACKUP_CONSTRUCTOR;
        targetStatic = false;
        targetExec = constructorBackup.targetExec();
        methodRequired = constructorBackup.required();
        methodOption = constructorBackup.option();
        minSdk = constructorBackup.minSdk();
        maxSdk = constructorBackup.maxSdk();
        callWay = constructorBackup.callWay();
        hookTriggerFieldName = constructorBackup.triggerFieldName();
        int versionCode = constructorBackup.appVersion();
        if (versionCode != 0) {
          minAppVersion = maxAppVersion = versionCode;
        } else {
          minAppVersion = constructorBackup.minAppVersion();
          maxAppVersion = constructorBackup.maxAppVersion();
        }
      } else {
        if (!Modifier.isStatic(m.getModifiers()))
          if (isMirror)
            throw new RedundantMethodErr(m);
        ExecutionMode executionMode = m.getAnnotation(ExecutionMode.class);
        if (executionMode != null) {
          runModeAnnotationCount += 1;
        }
        continue;
      }
      if (!hookTriggerFieldName.isEmpty()) {
        try {
          Field field = hooker.getDeclaredField(hookTriggerFieldName);
          field.setAccessible(true);
          boolean shouldHook = field.getBoolean(null);
          if (!shouldHook) {
            continue;
          }
        } catch (Exception e) {
          Albatross.log("access hookTriggerFieldName " + hookTriggerFieldName + " fail");
        }
      }
      if (minSdk != 0) {
        if (sdk < minSdk)
          continue;
      }
      if (maxSdk != 0) {
        if (sdk > maxSdk)
          continue;
      }
      if (currentAppVersion < minAppVersion || currentAppVersion > maxAppVersion)
        continue;
      Class<?>[] mParameterTypes = m.getParameterTypes();
      Annotation[][] parameterAnnotations = m.getParameterAnnotations();
      boolean isHookStatic = Modifier.isStatic(m.getModifiers());
      if (targetClass == TargetClass.class) {
        try {
          if (!targetStatic && isHookStatic && mParameterTypes.length == 0) {
            throw new HookerStructErr("An instance method must have at least one parameter to save this");
          }
          targetClass = getTargetClass(defaultClass, className, targetStatic ? null : (isHookStatic ? mParameterTypes[0] : null), loader);
        } catch (ClassNotFoundException e) {
          log("Cannot find target class for " + m + ":" + e);
          if (methodRequired) {
            throw new RequiredMethodErr("required method target class is not find", annotations[0]);
          }
          continue;
        } catch (ArrayIndexOutOfBoundsException e) {
          throw new RequiredThisErr(m);
        }
      }
      if (targetClass != null && targetClass.isInterface())
        throw new HookInterfaceErr(targetClass);

      Class<?>[] argTypes;
      Method targetMethod = null;
      Constructor<?> targetConstructor = null;
      if (hookWay.v <= HookAction.BACKUP_METHOD.v && (methodMarkAlias = m.getAnnotation(ByName.class)) != null) {
        argTypes = null;
        try {
          if ((methodOption & DefOption.VIRTUAL) == 0)
            targetMethod = ReflectUtils.findDeclaredMethodByName(targetClass, methodMarkAlias.value(), methodMarkAlias.onlyAnno());
          else
            targetMethod = ReflectUtils.findMethodByName(targetClass, methodMarkAlias.value(), methodMarkAlias.onlyAnno());
          checkArgument = true;
        } catch (NoSuchMethodException ignore) {
          log("Wrong target method for " + m);
          if (methodRequired) {
            throw new RequiredMethodErr("Wrong target method for " + m, annotations[0]);
          }
        }
      } else {
        try {
          if (classNameArgs.length > 0) {
            argTypes = getArgumentTypesFromString(classNameArgs, loader, false);
            checkArgument = true;
          } else {
            checkArgument = false;
            argTypes = getArgumentTypes(dependencies, parameterAnnotations, targetClass, mParameterTypes, loader, targetStatic, isHookStatic);
          }
        } catch (ClassNotFoundException e) {
          if (methodRequired) {
            throw new RequiredMethodErr("required method argument class is not find:" + e.getMessage(), annotations[0]);
          }
          log("Cannot find target method argument for " + m);
          continue;
        } catch (FindMethodException e) {
          CheckParameterTypesResult subArgTypes = e.subArgTypes;
          if (!isMirror)
            subArgTypes.excludeMethod = m;
          if (hookWay.v <= HookAction.BACKUP_METHOD.v) {
            String name;
            if (hookWay == HookAction.HOOK_METHOD)
              name = getSplitValue(HOOK_SUFFIX, m.getName());
            else
              name = getSplitValue(BACKUP_SUFFIX, m.getName());
            if (targetClass != null) {
              if ((methodOption & DefOption.VIRTUAL) == 0) {
                targetMethod = ReflectUtils.findDeclaredMethodWithType(targetClass, name, e.argTypes, subArgTypes);
                if (targetMethod == null) {
                  for (String alias : aliases) {
                    targetMethod = ReflectUtils.findDeclaredMethodWithType(targetClass, alias, e.argTypes, subArgTypes);
                    if (targetMethod != null)
                      break;
                  }
                }
              } else {
                targetMethod = ReflectUtils.findMethodWithType(targetClass, name, e.argTypes, subArgTypes);
                if (targetMethod == null) {
                  for (String alias : aliases) {
                    targetMethod = ReflectUtils.findMethodWithType(targetClass, alias, e.argTypes, subArgTypes);
                    if (targetMethod != null)
                      break;
                  }
                }
              }
            }
            if (targetMethod == null) {
              log("Cannot find target method argument for " + m);
              if (methodRequired) {
                throw new RequiredMethodErr("required method argument class is not find:" + e.getMessage(), annotations[0]);
              }
              continue;
            }
          } else {
            if (targetClass != null)
              targetConstructor = ReflectUtils.findDeclaredConstructorWithType(targetClass, e.argTypes, subArgTypes);
            if (targetConstructor == null) {
              log("Cannot find target constructor  for " + m);
              if (methodRequired) {
                throw new RequiredMethodErr("required target constructor is not find:" + e.getMessage(), annotations[0]);
              }
              continue;
            }
          }
          argTypes = e.argTypes;
        }
      }
      switch (hookWay) {
        case HOOK_METHOD:
        case BACKUP_METHOD: {
          if (targetMethod == null) {
            try {
              if (hookWay == HookAction.HOOK_METHOD)
                methodName = getSplitValue(HOOK_SUFFIX, m.getName());
              else
                methodName = getSplitValue(BACKUP_SUFFIX, m.getName());
              if ((methodOption & DefOption.VIRTUAL) == 0)
                targetMethod = targetClass.getDeclaredMethod(methodName, argTypes);
              else
                targetMethod = ReflectUtils.findMethod(targetClass, methodName, argTypes);
            } catch (Exception e) {
              for (String alias : aliases) {
                try {
                  if ((methodOption & DefOption.VIRTUAL) == 0)
                    targetMethod = targetClass.getDeclaredMethod(alias, argTypes);
                  else
                    targetMethod = ReflectUtils.findMethod(targetClass, alias, argTypes);
                  break;
                } catch (Exception ignore) {
                }
              }
            }
          }
          if (targetMethod != null) {
            try {
              checkMethodReturn(dependencies, targetMethod, m);
              if ((methodOption & DefOption.NOTHING) == 0) {
                if (hookWay == HookAction.HOOK_METHOD)
                  putHook(hookRecord, targetMethod, m, needBackup, targetExec, hookerExec).checkMethSign = checkArgument;
                else if (callWay == CURRENT)
                  putBackup(hookRecord, targetMethod, m, targetExec).checkMethSign = checkArgument;
                else {
                  putMirrorBackup(backupRecords, targetMethod, m, targetExec, callWay).checkMethSign = checkArgument;
                }
              }
            } catch (AlbatrossErr e) {
              throw e;
            } catch (Exception e) {
              log("Wrong target method for " + m, e);
              if (methodRequired) {
                throw new RequiredMethodErr("Wrong target method for " + m, annotations[0]);
              }
            }
          } else {
            log("Cannot find target method for " + m);
            if (methodRequired) {
              throw new RequiredMethodErr("Cannot find target method for " + m, annotations[0]);
            }
          }
          break;
        }
        case HOOK_CONSTRUCTOR:
        case BACKUP_CONSTRUCTOR: {
          if (targetConstructor == null) {
            try {
              targetConstructor = targetClass.getDeclaredConstructor(argTypes);
            } catch (NoSuchMethodException e) {
              log("Cannot find target constructor for " + m);
              if (methodRequired) {
                throw new RequiredMethodErr("Cannot find target constructor for " + m, annotations[0]);
              }
            }
          }
          if (targetConstructor != null) {
            try {
              checkMethodReturn(dependencies, targetConstructor, m);
              if ((methodOption & DefOption.NOTHING) == 0) {
                if (hookWay == HookAction.HOOK_CONSTRUCTOR)
                  putHook(hookRecord, targetConstructor, m, needBackup, targetExec, hookerExec).checkMethSign = checkArgument;
                else if (callWay == CURRENT)
                  putBackup(hookRecord, targetConstructor, m, targetExec).checkMethSign = checkArgument;
                else {
                  putMirrorBackup(backupRecords, targetConstructor, m, targetExec, callWay).checkMethSign = checkArgument;
                }
              }
            } catch (AlbatrossErr e) {
              throw e;
            } catch (Exception e) {
              log("Wrong target constructor for " + m, e);
              if (methodRequired) {
                throw new RequiredMethodErr("Wrong target constructor for " + m, annotations[0]);
              }
            }
          }
          break;
        }
      }
    }
    Collection<HookRecord> hookRecords = hookRecord.values();
    for (HookRecord hookMethod : hookRecords) {
      Method hook = hookMethod.hook;
      Method backup = hookMethod.backup;
      Member target = hookMethod.target;
      try {
        boolean result;
        if (hook != null) {
          if (hookMethod.targetExec == DEFAULT_OPTION)
            hookMethod.targetExec = targetDefaultExecOption;
          if (hookMethod.hookerExec == DEFAULT_OPTION) {
            if (hook == backup)
              hookMethod.hookerExec = hookerBackupDefaultExecOption;
            else
              hookMethod.hookerExec = hookerDefaultExecOption;
          }
          result = Albatross.backupAndHook(target, hook, backup, hookMethod.checkMethSign, false, dependencies, hookMethod.targetExec, hookMethod.hookerExec);
        } else {
          if (hookMethod.targetExec == DEFAULT_OPTION)
            hookMethod.targetExec = targetDefaultExecOption;
          result = Albatross.backup(target, backup, hookMethod.checkMethSign, false, dependencies, hookMethod.targetExec, CURRENT);
        }
        if (result) {
          if (!slotMap.isEmpty()) {
            String[] methodNames = new String[2];
            if (hook != null)
              methodNames[0] = hook.getName();
            if (backup != null)
              methodNames[1] = backup.getName();
            for (String name : methodNames) {
              if (name == null)
                continue;
              if (slotMap.containsKey(name)) {
                Object[] v = (Object[]) slotMap.get(name);
                FieldConfig fieldConfig = (FieldConfig) v[1];
                Field field = (Field) v[0];
                ReflectionBase slot_field = fieldConfig.constructor_slot.newInstance(target);
                Class<?> expectClass = ReflectionBase.getFieldGenericType(field);
                boolean checkFail = false;
                if (expectClass != null && expectClass != Object.class) {
                  Class<?> realType = slot_field.getRealType();
                  if ((!expectClass.isAssignableFrom(realType)) && !(realType == void.class && expectClass == Void.class)) {
                    if (!checkTargetClass(dependencies, expectClass, realType)) {
                      checkFail = true;
                      log(String.format("wrong filed %s type,expect %s get %s", field.getName(), expectClass.getName(), realType.getName()));
                    }
                  }
                }
                if (!checkFail) {
                  field.set(null, slot_field);
                  successCount += 1;
                }
                slotMap.remove(name);
              }
            }
          }
          successCount += 1;
          if (hook != null) {
            if (hook == backup)
              log("Hooked " + target + ": hookBackup=" + hook);
            else
              log("Hooked " + target + ": hook=" + hook + (backup == null ? "" : ", backup=" + backup));
          } else
            log("Backup " + target + ": backup=" + backup);
        }
      } catch (AlbatrossErr e) {
        log("Failed to hook  " + target, e);
        throw e;
      } catch (Throwable t) {
        log("Failed to hook " + target + ": hook=" + hook + (backup == null ? "" : ", backup=" + backup), t);
      }
    }

    for (BackupRecord backupRecord : backupRecords) {
      Method backup = backupRecord.backup;
      Member target = backupRecord.target;
      try {
        boolean result;
        if (backupRecord.targetExec == DEFAULT_OPTION)
          backupRecord.targetExec = targetDefaultExecOption;
        result = Albatross.backup(target, backup, backupRecord.checkMethSign, false, dependencies, backupRecord.targetExec, backupRecord.backupWay);
        if (result) {
          if (!slotMap.isEmpty()) {
            String name = backup.getName();
            if (slotMap.containsKey(name)) {
              Object[] v = (Object[]) slotMap.get(name);
              FieldConfig fieldConfig = (FieldConfig) v[1];
              Field field = (Field) v[0];
              ReflectionBase slot_field = fieldConfig.constructor_slot.newInstance(target);
              Class<?> expectClass = ReflectionBase.getFieldGenericType(field);
              boolean checkFail = false;
              if (expectClass != null && expectClass != Object.class) {
                Class<?> realType = slot_field.getRealType();
                if ((!expectClass.isAssignableFrom(realType)) && !(realType == void.class && expectClass == Void.class)) {
                  if (!checkTargetClass(dependencies, expectClass, realType)) {
                    checkFail = true;
                    log(String.format("wrong filed %s type,expect %s get %s", field.getName(), expectClass.getName(), realType.getName()));
                  }
                }
              }
              if (!checkFail) {
                field.set(null, slot_field);
                successCount += 1;
              }
              slotMap.remove(name);
            }
          }
          successCount += 1;
          log("Mirror " + target + ": backup=" + backup);
        }
      } catch (AlbatrossErr e) {
        log("Failed to mirror  " + target, e);
        throw e;
      } catch (Throwable t) {
        log("Failed to mirror " + target + ": backup=" + backup, t);
      }
    }
    if (!isDebug) {
      if (hookerDefaultExecOption != DO_NOTHING) {
        if (runModeAnnotationCount == 0)
          compileClass(hooker, hookerDefaultExecOption);
        else
          compileClassByAnnotation(hooker, hookerDefaultExecOption);
      }
      if (defaultClass != null && targetClassExecOption != DO_NOTHING) {
        Albatross.log("try compile targetClass:" + defaultClass.getName());
        compileClass(defaultClass, targetClassExecOption);
      }
    }
//    if (!dependencies.isEmpty()) {
//      successCount += hookDependency(dependencies);
//    }
    return successCount;
  }


  private static int unhookClassInternal(Class<?> hooker, ClassLoader loader, Class<?> defaultClass) throws AlbatrossErr {
    if (initStatus > STATUS_INIT_OK) {
      return -2;
    }
    if (!isHooked(hooker)) {
      return -1;
    }
    HashMap<Object, HookRecord> hookRecord = new HashMap<>();
    List<BackupRecord> backupRecords = new ArrayList<>();
    TargetClass targetClassAnno = hooker.getAnnotation(TargetClass.class);
    boolean isMirror = true;
    if (targetClassAnno != null) {
      isMirror = targetClassAnno.image();
    }
    if (defaultClass == null) {
      if (targetClassAnno != null) {
        defaultClass = getTargetClassFromAnnotation(targetClassAnno, loader);
        if (defaultClass == TargetClass.class)
          defaultClass = null;
        if (defaultClass != null) {
          if (loader == null)
            loader = defaultClass.getClassLoader();
        } else if (targetClassAnno.pendingHook()) {
          /* 目标类还没出现 = 装钩时只登记了 pendingMap。unhook 必须把登记撤掉，
           * 否则类初始化时 onClassInit 仍会把它装上（hook 复活）。Java 侧清表的同时
           * 调 removePendingHookNative 清 native 侧，避免这个名字长期留在类初始化
           * 回调的热路径上。 */
          removePendingHook(targetClassAnno, hooker);
          return 0;
        } else if (targetClassAnno.required()) {
          return 0;
        }
      }
    } else {
      if (loader == null) {
        loader = defaultClass.getClassLoader();
      }
    }
    if (defaultClass != null) {
      if (defaultClass.isInterface())
        return 0;
      if (!(defaultClass.getClassLoader() instanceof BaseDexClassLoader)) {
        addToVisit(defaultClass);
      } else if (targetClassAnno == null) {
        isMirror = hooker != defaultClass;
        if (isMirror) {
          Class<?> superclass = hooker.getSuperclass();
          if (superclass != null && superclass != Object.class) {
            if (defaultClass != null)
              if (ReflectUtils.isInstanceOf(hooker, defaultClass))
                isMirror = false;
            if (isMirror) {
              throw new MirrorExtendErr(hooker);
            }
          }
        }
      }
    }
    int successCount;
    boolean fieldEnable = !containsFlags(FLAG_FIELD_INVALID);
    if (fieldEnable)
      successCount = unBackupHookerFieldNative(hooker);
    else
      successCount = 0;
    Field[] fields = hooker.getDeclaredFields();
    Set<Class<?>> dependencies = null;
    Map<String, Object> slotMap = new HashMap<>();

    if (defaultClass != null) {
      for (Field field : fields) {
        boolean isStatic = Modifier.isStatic(field.getModifiers());
        if (!isStatic)
          continue;
        Class<?> type = field.getType();
        if (type == Class.class) {
          if (field.getName().equals("Class")) {
            field.setAccessible(true);
            try {
              field.set(null, null);
              successCount += 1;
            } catch (IllegalAccessException e) {
            }
          }
          continue;
        }
        FieldConfig fieldConfig = fieldClsMap.get(type);
        if (fieldConfig != null) {
          try {
            field.setAccessible(true);
            field.set(null, null);
            successCount += 1;
          } catch (Exception e) {
            Albatross.log("Reflection", e);
          }
        }
      }
    }

    boolean checkArgument = false;
    String methodName;
    MethodHookBackup hookBackup;
    StaticMethodHook staticMethodHook;
    MethodHook methodHook;
    StaticMethodHookBackup staticMethodHookBackup;
    ConstructorHook constructorHook;
    ConstructorHookBackup constructorHookBackup;
    MethodBackup methodBackup;
    StaticMethodBackup staticMethodBackup;
    ConstructorBackup constructorBackup;
    boolean needBackup = false;
    String[] aliases = null;
    int sdk = Build.VERSION.SDK_INT;
    byte methodOption;
    byte callWay = CURRENT;
    int targetExec = DO_NOTHING;
    int hookerExec = DO_NOTHING;
    for (Method m : hooker.getDeclaredMethods()) {
      Annotation[] annotations = m.getAnnotations();
      if (annotations.length == 0) {
        continue;
      }
      byte minSdk;
      byte maxSdk;
      boolean targetStatic;
      Class<?> targetClass;
      String[] className;
      String[] classNameArgs;
      HookAction hookWay;
      ByName methodMarkAlias;
      if ((hookBackup = m.getAnnotation(MethodHookBackup.class)) != null) {
        targetStatic = hookBackup.isStatic();
        className = hookBackup.className();
        classNameArgs = hookBackup.value();
        needBackup = true;
        targetClass = hookBackup.targetClass();
        aliases = hookBackup.name();
        hookWay = HookAction.HOOK_METHOD;
        methodOption = hookBackup.option();
        minSdk = hookBackup.minSdk();
        maxSdk = hookBackup.maxSdk();
        callWay = hookBackup.callWay();
      } else if ((methodHook = m.getAnnotation(MethodHook.class)) != null) {
        targetStatic = methodHook.isStatic();
        targetClass = methodHook.targetClass();
        classNameArgs = methodHook.value();
        if ((methodBackup = m.getAnnotation(MethodBackup.class)) != null) {
          needBackup = true;
          callWay = methodBackup.callWay();
        } else
          needBackup = false;
        aliases = methodHook.name();
        className = methodHook.className();
        hookWay = HookAction.HOOK_METHOD;
        methodOption = methodHook.option();
        minSdk = methodHook.minSdk();
        maxSdk = methodHook.maxSdk();
      } else if ((staticMethodHook = m.getAnnotation(StaticMethodHook.class)) != null) {
        targetStatic = true;
        targetClass = staticMethodHook.targetClass();
        classNameArgs = staticMethodHook.value();
        if ((staticMethodBackup = m.getAnnotation(StaticMethodBackup.class)) != null) {
          needBackup = true;
          callWay = staticMethodBackup.callWay();
        } else
          needBackup = false;
        className = staticMethodHook.className();
        aliases = staticMethodHook.name();
        hookWay = HookAction.HOOK_METHOD;
        methodOption = staticMethodHook.option();
        minSdk = staticMethodHook.minSdk();
        maxSdk = staticMethodHook.maxSdk();
      } else if ((staticMethodHookBackup = m.getAnnotation(StaticMethodHookBackup.class)) != null) {
        targetStatic = true;
        targetClass = staticMethodHookBackup.targetClass();
        classNameArgs = staticMethodHookBackup.value();
        needBackup = true;
        aliases = staticMethodHookBackup.name();
        hookWay = HookAction.HOOK_METHOD;
        className = staticMethodHookBackup.className();
        methodOption = staticMethodHookBackup.option();
        minSdk = staticMethodHookBackup.minSdk();
        maxSdk = staticMethodHookBackup.maxSdk();
        callWay = staticMethodHookBackup.callWay();
      } else if ((constructorHook = m.getAnnotation(ConstructorHook.class)) != null) {
        hookWay = HookAction.HOOK_CONSTRUCTOR;
        targetStatic = false;
        targetClass = constructorHook.targetClass();
        classNameArgs = constructorHook.value();
        if ((constructorBackup = m.getAnnotation(ConstructorBackup.class)) != null) {
          needBackup = true;
          callWay = constructorBackup.callWay();
        } else
          needBackup = false;
        className = constructorHook.className();
        methodOption = constructorHook.option();
        minSdk = constructorHook.minSdk();
        maxSdk = constructorHook.maxSdk();
      } else if ((constructorHookBackup = m.getAnnotation(ConstructorHookBackup.class)) != null) {
        hookWay = HookAction.HOOK_CONSTRUCTOR;
        targetClass = constructorHookBackup.targetClass();
        classNameArgs = constructorHookBackup.value();
        className = constructorHookBackup.className();
        needBackup = true;
        targetStatic = false;
        methodOption = constructorHookBackup.option();
        minSdk = constructorHookBackup.minSdk();
        maxSdk = constructorHookBackup.maxSdk();
        callWay = constructorHookBackup.callWay();
      } else if ((methodBackup = m.getAnnotation(MethodBackup.class)) != null) {
        targetStatic = methodBackup.isStatic();
        targetClass = methodBackup.targetClass();
        className = methodBackup.className();
        classNameArgs = methodBackup.value();
        hookWay = HookAction.BACKUP_METHOD;
        aliases = methodBackup.name();
        methodOption = methodBackup.option();
        minSdk = methodBackup.minSdk();
        maxSdk = methodBackup.maxSdk();
        callWay = methodBackup.callWay();
      } else if ((staticMethodBackup = m.getAnnotation(StaticMethodBackup.class)) != null) {
        targetStatic = true;
        targetClass = staticMethodBackup.targetClass();
        className = staticMethodBackup.className();
        classNameArgs = staticMethodBackup.value();
        aliases = staticMethodBackup.name();
        hookWay = HookAction.BACKUP_METHOD;
        methodOption = staticMethodBackup.option();
        minSdk = staticMethodBackup.minSdk();
        maxSdk = staticMethodBackup.maxSdk();
        callWay = staticMethodBackup.callWay();
      } else if ((constructorBackup = m.getAnnotation(ConstructorBackup.class)) != null) {
        targetClass = constructorBackup.targetClass();
        classNameArgs = constructorBackup.value();
        className = constructorBackup.className();
        hookWay = HookAction.BACKUP_CONSTRUCTOR;
        targetStatic = false;
        methodOption = constructorBackup.option();
        minSdk = constructorBackup.minSdk();
        maxSdk = constructorBackup.maxSdk();
        callWay = constructorBackup.callWay();
      } else {
        if (!Modifier.isStatic(m.getModifiers()))
          if (isMirror)
            throw new RedundantMethodErr(m);
        continue;
      }
      if (minSdk != 0) {
        if (sdk < minSdk)
          continue;
      }
      if (maxSdk != 0) {
        if (sdk > maxSdk)
          continue;
      }
      Class<?>[] mParameterTypes = m.getParameterTypes();
      Annotation[][] parameterAnnotations = m.getParameterAnnotations();
      boolean isHookStatic = Modifier.isStatic(m.getModifiers());
      if (targetClass == TargetClass.class) {
        try {
          targetClass = getTargetClass(defaultClass, className, targetStatic ? null : (isHookStatic ? mParameterTypes[0] : null), loader);
        } catch (ClassNotFoundException e) {
          continue;
        } catch (ArrayIndexOutOfBoundsException e) {
          throw new RequiredThisErr(m);
        }
      }
      Class<?>[] argTypes;
      Method targetMethod = null;
      Constructor<?> targetConstructor = null;
      if (hookWay.v <= HookAction.BACKUP_METHOD.v && (methodMarkAlias = m.getAnnotation(ByName.class)) != null) {
        argTypes = null;
        try {
          if ((methodOption & DefOption.VIRTUAL) == 0)
            targetMethod = ReflectUtils.findDeclaredMethodByName(targetClass, methodMarkAlias.value(), methodMarkAlias.onlyAnno());
          else
            targetMethod = ReflectUtils.findMethodByName(targetClass, methodMarkAlias.value(), methodMarkAlias.onlyAnno());
          checkArgument = true;
        } catch (NoSuchMethodException ignore) {
        }
      } else {
        try {
          if (classNameArgs.length > 0) {
            argTypes = getArgumentTypesFromString(classNameArgs, loader, false);
            checkArgument = true;
          } else {
            checkArgument = false;
            argTypes = getArgumentTypes(dependencies, parameterAnnotations, targetClass, mParameterTypes, loader, targetStatic, isHookStatic);
          }
        } catch (ClassNotFoundException e) {
          continue;
        } catch (FindMethodException e) {
          CheckParameterTypesResult subArgTypes = e.subArgTypes;
          if (!isMirror)
            subArgTypes.excludeMethod = m;
          if (hookWay.v <= HookAction.BACKUP_METHOD.v) {
            String name;
            if (hookWay == HookAction.HOOK_METHOD)
              name = getSplitValue(HOOK_SUFFIX, m.getName());
            else
              name = getSplitValue(BACKUP_SUFFIX, m.getName());
            if ((methodOption & DefOption.VIRTUAL) == 0) {
              targetMethod = ReflectUtils.findDeclaredMethodWithType(targetClass, name, e.argTypes, subArgTypes);
              if (targetMethod == null) {
                for (String alias : aliases) {
                  targetMethod = ReflectUtils.findDeclaredMethodWithType(targetClass, alias, e.argTypes, subArgTypes);
                  if (targetMethod != null)
                    break;
                }
              }
            } else {
              targetMethod = ReflectUtils.findMethodWithType(targetClass, name, e.argTypes, subArgTypes);
              if (targetMethod == null) {
                for (String alias : aliases) {
                  targetMethod = ReflectUtils.findMethodWithType(targetClass, alias, e.argTypes, subArgTypes);
                  if (targetMethod != null)
                    break;
                }
              }
            }
            if (targetMethod == null) {
              continue;
            }
          } else {
            targetConstructor = ReflectUtils.findDeclaredConstructorWithType(targetClass, e.argTypes, subArgTypes);
            if (targetConstructor == null) {
              continue;
            }
          }
          argTypes = e.argTypes;
        }
      }
      switch (hookWay) {
        case HOOK_METHOD:
        case BACKUP_METHOD: {
          if (targetMethod == null) {
            try {
              if (hookWay == HookAction.HOOK_METHOD)
                methodName = getSplitValue(HOOK_SUFFIX, m.getName());
              else
                methodName = getSplitValue(BACKUP_SUFFIX, m.getName());
              if ((methodOption & DefOption.VIRTUAL) == 0)
                targetMethod = targetClass.getDeclaredMethod(methodName, argTypes);
              else
                targetMethod = ReflectUtils.findMethod(targetClass, methodName, argTypes);
            } catch (Exception e) {
              for (String alias : aliases) {
                try {
                  if ((methodOption & DefOption.VIRTUAL) == 0)
                    targetMethod = targetClass.getDeclaredMethod(alias, argTypes);
                  else
                    targetMethod = ReflectUtils.findMethod(targetClass, alias, argTypes);
                  break;
                } catch (Exception ignore) {
                }
              }
            }
          }
          if (targetMethod != null) {
            try {
              checkMethodReturn(dependencies, targetMethod, m);
              if ((methodOption & DefOption.NOTHING) == 0) {
                if (hookWay == HookAction.HOOK_METHOD)
                  putHook(hookRecord, targetMethod, m, needBackup, targetExec, hookerExec).checkMethSign = checkArgument;
                else if (callWay == CURRENT)
                  putBackup(hookRecord, targetMethod, m, targetExec).checkMethSign = checkArgument;
                else {
                  putMirrorBackup(backupRecords, targetMethod, m, targetExec, callWay).checkMethSign = checkArgument;
                }
              }
            } catch (AlbatrossErr e) {
              throw e;
            } catch (Exception e) {
              log("Wrong target method for " + m, e);
            }
          } else {
            log("Cannot find target method for " + m);
          }
          break;
        }
        case HOOK_CONSTRUCTOR:
        case BACKUP_CONSTRUCTOR: {
          if (targetConstructor == null) {
            try {
              targetConstructor = targetClass.getDeclaredConstructor(argTypes);
            } catch (NoSuchMethodException e) {
            }
          }
          if (targetConstructor != null) {
            try {
              checkMethodReturn(dependencies, targetConstructor, m);
              if ((methodOption & DefOption.NOTHING) == 0) {
                if (hookWay == HookAction.HOOK_CONSTRUCTOR)
                  putHook(hookRecord, targetConstructor, m, needBackup, targetExec, hookerExec).checkMethSign = checkArgument;
                else if (callWay == CURRENT)
                  putBackup(hookRecord, targetConstructor, m, targetExec).checkMethSign = checkArgument;
                else {
                  putMirrorBackup(backupRecords, targetConstructor, m, targetExec, callWay).checkMethSign = checkArgument;
                }
              }
            } catch (AlbatrossErr e) {
              throw e;
            } catch (Exception e) {
            }
          }
          break;
        }
      }
    }
    Collection<HookRecord> hookRecords = hookRecord.values();
    for (HookRecord hookMethod : hookRecords) {
      Method hook = hookMethod.hook;
      Method backup = hookMethod.backup;
      Member target = hookMethod.target;
      try {
        boolean result;
        if (hook != null) {
          result = Albatross.unhookNative(target, hook, backup) == 0;
        } else {
          result = Albatross.unBackupNative(backup, CURRENT) == 0;
        }
        if (result) {
          if (!slotMap.isEmpty()) {
            String[] methodNames = new String[2];
            if (hook != null)
              methodNames[0] = hook.getName();
            if (backup != null)
              methodNames[1] = backup.getName();
            for (String name : methodNames) {
              if (name == null)
                continue;
              if (slotMap.containsKey(name)) {
                Object[] v = (Object[]) slotMap.get(name);
                Field field = (Field) v[0];
                field.set(null, null);
                successCount += 1;
                slotMap.remove(name);
              }
            }
          }
          successCount += 1;
        }
      } catch (Throwable t) {
        log("Failed to hook " + target + ": hook=" + hook + (backup == null ? "" : ", backup=" + backup), t);
      }
    }
    for (BackupRecord backupRecord : backupRecords) {
      Method backup = backupRecord.backup;
      Member target = backupRecord.target;
      try {
        boolean result;
        result = Albatross.unBackupNative(backup, backupRecord.backupWay) == 0;
        if (result) {
          if (!slotMap.isEmpty()) {
            String name = backup.getName();
            if (slotMap.containsKey(name)) {
              Object[] v = (Object[]) slotMap.get(name);
              Field field = (Field) v[0];
              field.set(null, null);
              successCount += 1;
              slotMap.remove(name);
            }
          }
          successCount += 1;
          log("Mirror " + target + ": backup=" + backup);
        }
      } catch (Throwable t) {
        log("Failed to mirror " + target + ": backup=" + backup, t);
      }
    }
    return successCount;
  }


  private static Map<Class<? extends ReflectionBase>, FieldConfig> fieldClsMap;
  private static Map<Class<?>, Class<?>> primBoxMap;

  static class FieldConfig {
    Constructor<? extends ReflectionBase> constructor;
    Constructor<? extends ReflectionBase> constructor_slot;
    Class<?> clz;
    boolean needClz;

    FieldConfig(Constructor<? extends ReflectionBase> constructor, Class<?> clz) {
      this.constructor = constructor;
      this.clz = clz;
      if (constructor.getGenericParameterTypes().length == 1)
        needClz = false;
      else
        needClz = true;
    }
  }

  private static void putFieldClass(Class<? extends ReflectionBase> fieldClz, boolean needClz, Class<?> clz) {
    try {
      Constructor<? extends ReflectionBase> constructor, constructor_slot = null;
      if (needClz) {
        constructor = fieldClz.getConstructor(Set.class, Class.class, Field.class);
        constructor_slot = fieldClz.getConstructor(Object.class);
      } else {
        constructor = fieldClz.getConstructor(Field.class);
      }
      FieldConfig fieldConfig = new FieldConfig(constructor, clz);
      fieldConfig.constructor_slot = constructor_slot;
      fieldClsMap.put(fieldClz, fieldConfig);
    } catch (NoSuchMethodException e) {
      Albatross.log("putField", e);
    }
  }

  private static void initField() {
    try {
      fieldClsMap = new ArrayMap<>();
      putFieldClass(BooleanFieldDef.class, false, boolean.class);
      putFieldClass(ByteFieldDef.class, false, byte.class);
      putFieldClass(CharFieldDef.class, false, char.class);
      putFieldClass(ShortFieldDef.class, false, short.class);
      putFieldClass(IntFieldDef.class, false, int.class);
      putFieldClass(LongFieldDef.class, false, long.class);
      putFieldClass(FloatFieldDef.class, false, float.class);
      putFieldClass(DoubleFieldDef.class, false, double.class);

      putFieldClass(StaticBoolFieldDef.class, false, boolean.class);
      putFieldClass(StaticByteFieldDef.class, false, byte.class);
      putFieldClass(StaticCharFieldDef.class, false, char.class);
      putFieldClass(StaticShortFieldDef.class, false, short.class);
      putFieldClass(StaticIntConstFieldDef.class, false, int.class);
      putFieldClass(StaticIntFieldDef.class, false, int.class);
      putFieldClass(StaticLongFieldDef.class, false, long.class);
      putFieldClass(StaticFloatFieldDef.class, false, float.class);
      putFieldClass(StaticDoubleFieldDef.class, false, double.class);

      putFieldClass(FieldDef.class, false, null);
      putFieldClass(StaticFieldDef.class, false, null);
      putFieldClass(ConstructorDef.class, true, null);
      putFieldClass(MethodDef.class, true, null);
      putFieldClass(StaticMethodDef.class, true, null);
      putFieldClass(VoidMethodDef.class, true, void.class);
      putFieldClass(BooleanMethodDef.class, true, boolean.class);
      putFieldClass(IntMethodDef.class, true, int.class);
      putFieldClass(StaticIntMethodDef.class, true, int.class);
      putFieldClass(StaticVoidMethodDef.class, true, void.class);
    } catch (Exception e) {
      Albatross.log("initField", e);
    }
    primBoxMap = new ArrayMap<>();
    primBoxMap.put(void.class, Void.class);
    primBoxMap.put(boolean.class, Boolean.class);
    primBoxMap.put(char.class, Character.class);
    primBoxMap.put(byte.class, Byte.class);
    primBoxMap.put(short.class, Short.class);
    primBoxMap.put(int.class, Integer.class);
    primBoxMap.put(float.class, Float.class);
    primBoxMap.put(long.class, Long.class);
    primBoxMap.put(double.class, Double.class);
    try {
      Field field = _$.class.getDeclaredField("s1");
      Field field2 = _$.class.getDeclaredField("s2");
      int accessFlags = field.getModifiers();
      int fieldStatus = initFieldOffsetNative(field, field2, accessFlags, _$.class);
      runtimeFlags &= ~(FLAG_FIELD_BACKUP_INSTANCE | FLAG_FIELD_BACKUP_STATIC);
      switch (fieldStatus) {
        case 0:
          runtimeFlags |= FLAG_FIELD_BACKUP_BAN;
          break;
        case 1:
          runtimeFlags |= FLAG_FIELD_BACKUP_INSTANCE;
          break;
        case 2:
          runtimeFlags |= FLAG_FIELD_BACKUP_INSTANCE | FLAG_FIELD_BACKUP_STATIC;
          break;
      }
    } catch (Exception e) {
      Albatross.log("initFieldOffsetNative", e);
    }
  }


  public static native <T> T convert(Object object, Class<T> hooker);

  public static native boolean isMainThread();

  private static native boolean markHooked(Class<?> clz);

  private static native boolean markUnhooked(Class<?> clz);

  public static native boolean isHooked(Class<?> clz);

  static Set<Class<?>> toVisitedClass;

  public static boolean addToVisit(Class<?> clz) {
    if (Build.VERSION.SDK_INT > 27) {
      if (clz != null) {
        if (!toVisitedClass.contains(clz)) {
          toVisitedClass.add(clz);
          if (!(clz.getClassLoader() instanceof BaseDexClassLoader))
            markTargetClass(clz);
          return true;
        }
      }
    }
    return false;
  }

  private static native boolean markTargetClass(Class<?> clz);

  /* 事务 native 入口：C 侧（src/android/transaction_tasks.h）按线程维护嵌套 depth 与
   * 待排空任务队列，调用方之后必须在**同一线程**调 transactionEndNative。 */
  public static synchronized native int transactionBegin(boolean disableHidden);

  /**
   * 开启一个 hook 事务（不改变 hidden-api 豁免策略）。
   *
   * <p><b>Begin 与 End 必须在同一线程</b>：事务嵌套层数和待排空的任务队列（方法
   * recompile / code flush）都是 per-thread 的，{@link #transactionEnd(boolean)}
   * 只排空调用线程自己的队列。事务里排队的方法重编译/代码 flush 任务只在<b>本线程</b>
   * End 时执行；跨线程 End 不会排空它们——原线程之后不再 End 时，这些任务会滞留
   * （原线程再 End 仍会排空自己的队列）。{@code synchronized} 只序列化单次调用，
   * 不会把跨线程的 Begin/End 配对；请用同线程的 try/finally 或嵌套调用，不要在
   * 线程间拆开。
   */
  public static int transactionBegin() {
    return transactionBegin(false);
  }

  /**
   * 结束<b>本线程</b>开启的事务：{@code doTask=true} 执行本线程排队的任务（recompile /
   * code flush），{@code false} 丢弃（只跑 fail 回调）。
   *
   * <p>必须与同一线程上的 {@link #transactionBegin()} 配对。在没有 Begin 的线程上调用
   * <b>不会</b>排空别的线程的队列——C 侧会把全局 hidden-api 豁免 level 减一，并在该
   * level 归零时恢复/清理 hidden-api 豁免配置（Android 9+）、提交代码页
   * （{@code memory_commit_all_page}），同时按误用处理（不补配对）；这种误用 C 侧会打
   * 一条限次 WARN（超过 5 次静默），便于现场按日志定位。留在对方队列里的任务在原线程
   * 之后不再 End 时才会一直滞留，表现为钩子"装上了却不生效"。{@code synchronized}
   * 只保护单次调用，不能替代线程配对。
   */
  public static int transactionEnd(boolean doTask) {
    return transactionEnd(doTask, (runtimeFlags & FLAG_SUSPEND_VM) != 0);
  }

  /**
   * 同上，并显式指定提交时是否挂起 VM（{@code suspendVM}：code flush 阶段避免与并发
   * 执行/编译竞争）。
   *
   * <p>同样必须与同一线程的 {@link #transactionBegin()} 配对：跨线程调用不排空任何
   * 任务队列，只影响全局 hidden-api level（归零时还会恢复/清理豁免配置并提交代码页）；
   * 队列项留在原线程上，原线程之后不再 End 时才会一直滞留。
   */
  public static int transactionEnd(boolean doTask, boolean suspendVM) {
    int ret;
    if ((ret = transactionEndNative(doTask, suspendVM)) == 0) {
      toVisitedClass.clear();
      // 逐项摘除再处理：并发 hook 线程会在事务外往集合里加（hookMethod →
      // preventMethodInlining → addDecompileMethod），遍历期间集合不是静止的。
      // 旧实现直接 for-each + clear()：一边遍历一边被并发 add 会抛
      // ConcurrentModificationException；clear() 还会把并发新增的条目丢掉
      // （丢了就漏 decompile，hook 会被调用点的内联副本绕过）。
      drainToDecompile();
    }
    return ret;
  }

  /* 只排空调用线程自己的队列；本线程没有事务状态（= 没有配对的 Begin）时不动任何任务
   * 队列，只做一次全局 hidden-api level 递减。 */
  private static synchronized native int transactionEndNative(boolean doTask, boolean suspendVM);

  public static synchronized native int transactionLevel();


  //---------------------------------
  //final flag must exists
  private static final native int initFieldOffsetNative(Field field, Field field2, int accessFlags, Class<?> clz);

  private static final native int initMethodNative(Method initNativeMethod, Method method2, int initFlags, Class<?> clz);

  //---------------------------------

  private static native void registerMethodNative(Method ensureClassInitialized, Method onClassInit, Method appendLoaderMethod, Method compileCheck, Method onEnter, Method onExit, Method onExitPrim, Class<?> stubClass, Class<?> methodCallHook);

  private static native void registerSearchCallback(Method searchCallback, Method fieldCallback, Method classCallback);

  private static native void registerToStringMethod(Class<?> clz, Method toString);

  private static native void registerHookCallback(Method[] methods/*Method callVoid, Method callBool, Method callChar, Method callByte, Method callShort, Method callInt, Method callFloat,
                                                  Method callLong, Method callDouble, Method callObject*/);

  private static native int searchObjectNative(Class<?> clz, Object callback);

  private static native void searchClassNative(Object callback, int scope);

  private static native int searchSubClassNative(Object callback, Class<?> subClass, int scope);

  /** refIds 为该 clz 所在 dex 里的候选 method ref 索引；null = 按 callee 的同签名声明就地解析 */
  private static native int searchMethodCallerNative(Class<?> clz, Member callee, Object callback, boolean pickFirst, int[] refIds);

  private static native int searchFieldNative(Class<?> clz, Field field, Object callback, int operation, boolean pickFirst, int refId);

  private static native boolean isDexFileRefClassNative(Class<?> clz, long dexFile);

  private static native int dexFileRefMethodNative(Member m, long dexFile);

  /** callee 及其所有父类/接口里同签名声明在该 dex 中的 method ref 索引（去重；没有引用则为空数组） */
  private static native int[] dexFileRefMethodsNative(Member callee, long dexFile);

  /**
   * 预过滤：dex 里字节码 invoke 了 callee 同签名声明的类描述符（**不加载任何类**）。
   * 返回 null 表示预过滤不可用（旧库/异常），调用方退回逐类枚举。
   */
  private static native String[] callerClassesInDexNative(Member callee, long dexFile, int[] refIds);

  /** Java 侧 {@code dalvik.system.DexFile} 的 cookie 里包含的全部 native {@code DexFile*}（A10+） */
  private static native long[] dexFilesOfNative(Object dexFile);

  /**
   * 内联防护发现链路的诊断计数：[cookieOk, cookieUnavailable, indexBuilt, indexQueries]。
   * cookieUnavailable 应该恒为 0（A10+）；不为 0 说明 DexFile cookie 解析退化，调用方发现退回
   * 了"逐类枚举"的慢路径。
   */
  public static native int[] getInlinePreventStats();

  /**
   * 测试/诊断开关：强制让 dex cookie 解析返回"不可用"，用来覆盖 ≤P（mCookie 是 int/int[]）的
   * 逐类枚举回退路径。生产代码不要用。
   */
  public static native void setForceNoDexCookie(boolean force);

  private static native int dexFileRefFieldNative(Field f, long dexFile);

  public static native void decompileAll();


  @ExecutionMode(DISABLE_AOT)
  public static boolean classDexFileRefClass(Class<?> clz, Class<?> toRef) {
    Long dexFile = DexCacheH.dexFileOf(ClassH.dexCache.get(clz));
    if (dexFile == null) {
      log("classDexFileRefClass: dexFile unavailable for " + clz.getName());
      return false;
    }
    return isDexFileRefClassNative(toRef, dexFile);
  }


  public static int searchMethodCaller(Member method, ClassLoader classLoader, SearchCallback<Member> callback, boolean pickFirst) {
    return searchMethodCaller(method, classLoader, new MethodSearchCallback(callback), pickFirst);
  }

  public static int searchMethodCaller(Class<?> clz, Member callee, SearchCallback<Member> callback, boolean pickFirst) {
    return searchMethodCallerNative(clz, callee, callback, pickFirst, null);
  }

  public static int searchMethodCaller(Class<?> clz, Member callee, SearchCallback<Member> callback) {
    return searchMethodCallerNative(clz, callee, callback, true, null);
  }

  public static int searchFieldClassRef(Field field, Class<?> clz, int operation, FieldCallback callback) {
    return searchFieldNative(clz, field, callback, operation, false, -2);
  }

  @ExecutionMode(NATIVE_CODE)
  public static int searchField(Field field, int operation, FieldCallback callback, boolean pickFirst, boolean searchPlatform) {
    Class<?> declaringClass = field.getDeclaringClass();
    ClassLoader defineLoader = declaringClass.getClassLoader();
    FieldSearchCallback callbackDelegate = new FieldSearchCallback(callback);
    if (!(defineLoader instanceof BaseDexClassLoader)) {
      if (searchPlatform) {
        Map<Long, Integer> dexRefTable = new HashMap<>();
        searchBootClass((c, i) -> {
          int refId = dexRefTable.computeIfAbsent(i, (x) -> dexFileRefFieldNative(field, i));
          if (refId < 0)
            return SearchClassCallback.SKIP_CURRENT_DEX;
          searchFieldNative(c, field, callbackDelegate, operation, pickFirst, refId);
          return SearchClassCallback.CONTINUE;
        });
      }
      if (!callbackDelegate.carryOn)
        return callbackDelegate.count;
    } else {
      searchFieldRef(field, defineLoader, operation, callbackDelegate, pickFirst);
      if (!callbackDelegate.carryOn)
        return callbackDelegate.count;
    }
    String clzName = declaringClass.getName();
    try {
      for (ClassLoader classLoader : classLoaderList) {
        if (classLoader == defineLoader)
          continue;
        try {
          Class<?> c = Class.forName(clzName, false, classLoader);
          if (c == declaringClass) {
            searchFieldRef(field, classLoader, operation, callbackDelegate, pickFirst);
            if (!callbackDelegate.carryOn)
              return callbackDelegate.count;
          }
        } catch (Exception ignore) {
        }
      }
    } catch (Exception ignore) {
    }
    return callbackDelegate.count;
  }

  public static void searchBootClass(SearchClassCallback<?> callback) {
    searchClassNative(callback, SearchClassCallback.SCOPE_PLATFORM);
  }

  public static <T> int searchSubClass(SearchClassCallback<T> callback, Class<T> subClass, int searchScope) {
    return searchSubClassNative(callback, subClass, searchScope);
  }


  public static void searchApplicationClass(SearchClassCallback<?> callback) {
    searchClassNative(callback, SearchClassCallback.SCOPE_APPLICATION);
  }

  public static void searchClass(SearchClassCallback<?> callback, int scope) {
    searchClassNative(callback, scope);
  }


  /**
   * 读一个 classloader 的 {@code DexPathList.dexElements}（{@code FieldDef} + 运行期反射，与 AOT
   * 无关）。
   *
   * <p>返回 null 表示 FieldDef 还没绑定（init 期间）/绑定失败/字段读不到 —— 调用方据此降级，
   * 不要把它当成"空 loader"静默跳过。
   */
  private static Object[] dexElementsOf(ClassLoader classLoader) {
    if (BaseDexClassLoaderH.pathList == null || DexPathList.dexElements == null
        || Element.dexFile == null)
      return null;
    Object pathList = BaseDexClassLoaderH.pathList.get(classLoader);
    if (pathList == null)
      return null;
    return (Object[]) DexPathList.dexElements.get(pathList);
  }


  @ExecutionMode(DISABLE_AOT | RECOMPILE_OPTIMIZED)
  private static int searchMethodCaller(Member method, ClassLoader classLoader, MethodSearchCallback callbackDelegate, boolean pickFirst) {
    if (!(classLoader instanceof BaseDexClassLoader))
      return callbackDelegate.count;
    Object[] dexElements = dexElementsOf(classLoader);
    if (dexElements == null)
      return callbackDelegate.count;
    Map<Long, int[]> dexRefTable = new HashMap<>();
    for (Object dexElement : dexElements) {
      DexFile d = Element.dexFile.get(dexElement);
      if (d == null)
        continue;
      Enumeration<String> dexEntries = d.entries();
      while (dexEntries.hasMoreElements()) {
        String className = dexEntries.nextElement();
        try {
          Class<?> clz = Class.forName(className, false, classLoader);
          Long dexFile = DexCacheH.dexFileOf(ClassH.dexCache.get(clz));
          if (dexFile == null)
            continue;
          int[] refs = dexRefTable.computeIfAbsent(dexFile, k -> dexFileRefMethodsNative(method, dexFile));
          if (refs.length == 0) {
            continue;
          }
          searchMethodCallerNative(clz, method, callbackDelegate, pickFirst, refs);
          if (!callbackDelegate.carryOn)
            return callbackDelegate.count;
        } catch (Throwable ignore) {
        }
      }
    }
    return callbackDelegate.count;
  }


  @ExecutionMode(DISABLE_AOT | RECOMPILE_OPTIMIZED)
  private static int searchFieldRef(Field field, ClassLoader classLoader, int operation, FieldSearchCallback callbackDelegate, boolean pickFirst) {
    if (!(classLoader instanceof BaseDexClassLoader))
      return callbackDelegate.count;
    Object[] dexElements = dexElementsOf(classLoader);
    if (dexElements == null)
      return callbackDelegate.count;
    Map<Long, Integer> dexRefTable = new HashMap<>();
    for (Object dexElement : dexElements) {
      DexFile d = Element.dexFile.get(dexElement);
      if (d == null)
        continue;
      Enumeration<String> dexEntries = d.entries();
      while (dexEntries.hasMoreElements()) {
        String className = dexEntries.nextElement();
        try {
          Class<?> clz = Class.forName(className, false, classLoader);
          Long dexFile = DexCacheH.dexFileOf(ClassH.dexCache.get(clz));
          if (dexFile == null)
            continue;
          int refId = dexRefTable.computeIfAbsent(dexFile, k -> dexFileRefFieldNative(field, dexFile));
          if (refId < 0) {
            continue;
          }
          searchFieldNative(clz, field, callbackDelegate, operation, pickFirst, refId);
          if (!callbackDelegate.carryOn)
            return callbackDelegate.count;
        } catch (Throwable ignore) {
        }
      }
    }
    return callbackDelegate.count;
  }


  public static <T> int searchObject(Class<T> clz, SearchCallback<T> callback) {
    return searchObjectNative(clz, callback);
  }

  public static <T> List<T> searchObjects(Class<T> clz) {
    List<T> objects = new ArrayList<>();
    searchObject(clz, (o, i) -> {
      objects.add(o);
      return true;
    });
    return objects;
  }

  public static int searchMethodCallerFromClass(Member method, Class<?> clz, SearchCallback<Member> callback, boolean pickFirst) {
    return searchMethodCallerNative(clz, method, callback, pickFirst, null);
  }

  @ExecutionMode
  public static int searchMethodCaller(Member method, SearchCallback<Member> callback, boolean pickFirst, int searchScope) {
    Class<?> declaringClass = method.getDeclaringClass();
    ClassLoader defineLoader = declaringClass.getClassLoader();
    MethodSearchCallback callbackDelegate = new MethodSearchCallback(callback);
    if (!(defineLoader instanceof BaseDexClassLoader)) {
      if (searchScope == 0) {
        searchScope = SearchClassCallback.SCOPE_APPLICATION | SearchClassCallback.SCOPE_PLATFORM;
      }
      searchMethodCallerInLoadedClasses(method, callbackDelegate, pickFirst, searchScope);
      return callbackDelegate.count;
    } else {
      searchMethodCaller(method, defineLoader, callbackDelegate, pickFirst);
      if (!callbackDelegate.carryOn)
        return callbackDelegate.count;
    }
    String clzName = declaringClass.getName();
    try {
      for (ClassLoader classLoader : classLoaderList) {
        if (classLoader == defineLoader)
          continue;
        try {
          Class<?> c = Class.forName(clzName, false, classLoader);
          if (c == declaringClass) {
            searchMethodCaller(method, classLoader, callbackDelegate, pickFirst);
            if (!callbackDelegate.carryOn)
              return callbackDelegate.count;
          }
        } catch (Exception ignore) {
        }

      }
    } catch (Exception ignore) {
    }
    return callbackDelegate.count;
  }

  private static native void measureLayoutNative(Method method);

  private static native int measureClassLayout(Class<?> c, int dexClassDefIndex, int dexTypeIndex, int classSize, int objectSize,
                                               Class<?> c2, int dexClassDefIndex2, int dexTypeIndex2, int classSize2, int objectSize2);


  private static final List<ClassLoader> classLoaderList = new ArrayList<>();

  @Alias("appendLoader")
  public static boolean appendLoader(ClassLoader loader) {
    synchronized (classLoaderList) {
      if (classLoaderList.contains(loader))
        return false;
      ClassLoader parentClassLoader = loader.getParent();
      if (parentClassLoader == null && !(loader instanceof BaseDexClassLoader))
        return false;
      classLoaderList.add(loader);
      if (toDecompileMethod != null) {
        // 没有主线程 handler（无 ActivityThread 的进程）时不做这条延迟日志：
        // 直接 getMainHandler() 会 NPE，而 NPE 会从 ClassLoader 构造器里抛出去
        Handler handler = mainHandlerOrNull();
        if (handler != null)
          handler.postDelayed(() -> {
            String loaderName;
            try {
              loaderName = loader.toString();
            } catch (Exception e) {
              loaderName = loader.getClass().getName();
            }
            Albatross.log("new classLoader append:" + loaderName);
          }, 5000);
      }
    }
    return true;
  }

  public static List<ClassLoader> getClassLoaderList() {
    return classLoaderList;
  }

  /**
   * 进程内 ClassLoader 普查：每行 {@code tag|class|identityHash|toString}。
   *
   * <p>这是「零 ClassLoader 装载（Route A）」的验收判据：注入 + 载入插件之后，
   * 清单里不应该出现 {@code InMemoryDexClassLoader}，也不应该出现 agent / 插件
   * dex 的设备路径；且 {@code agent} 行的 identityHash 应**不同于** {@code app} 行
   * —— 定义目标是一个既有 loader（app 进程默认 system CL），我们的类不进 app
   * loader 自己的 ClassTable/DexCache。检测方枚举的就是这些 loader 的 toString。
   *
   * <p>用 identityHash 而不是 toString 判同一性：两个不同实例的 PathClassLoader
   * 覆盖同一个 apk 时 toString 完全相同。
   */
  public static String classLoaderCensus() {
    StringBuilder sb = new StringBuilder();
    List<ClassLoader> loaders = getClassLoaderList();
    synchronized (loaders) {
      for (ClassLoader loader : loaders) {
        if (loader == null)
          continue;
        appendCensusLine(sb, "loader", loader);
      }
    }
    appendCensusLine(sb, "agent", Albatross.class.getClassLoader());
    try {
      Application app = currentApplication();
      if (app != null)
        appendCensusLine(sb, "app", app.getClassLoader());
    } catch (Throwable ignore) {
    }
    return sb.toString();
  }

  private static void appendCensusLine(StringBuilder sb, String tag, ClassLoader loader) {
    if (loader == null) {
      sb.append(tag).append("|null|-|-\n");
      return;
    }
    sb.append(tag).append('|').append(loader.getClass().getName()).append('|')
        .append(System.identityHashCode(loader)).append('|').append(loader).append('\n');
  }

  private static String frameworkPackage;
  private static String frameworkPrefix;
  private static String corePrefix;

  /**
   * 框架自身的包根：canonical 构建是 {@code "qing.albatross"}，改名构建（A 档整树改名 /
   * B 档按次 dex 改名）是实际命名空间。
   *
   * <p>从 {@link Albatross} 自己的运行时类名派生：类名映射保持相对包深度（{@code core}
   * 这一层恒定），所以去掉"包段 + 类简单名"两段在 canonical 与任意命名空间下都成立。
   * <b>不要</b>在 Java 里硬编码 {@code "qing.albatross"}：改名构建里它是错的前缀，
   * 而且字面量本身就是载荷里的稳定特征。
   */
  public static String frameworkPackage() {
    String pkg = frameworkPackage;
    if (pkg == null) {
      String name = Albatross.class.getName();
      int classDot = name.lastIndexOf('.');
      int packageDot = classDot > 0 ? name.lastIndexOf('.', classDot - 1) : -1;
      pkg = packageDot > 0 ? name.substring(0, packageDot) : "";
      frameworkPackage = pkg;
    }
    return pkg;
  }

  /**
   * 框架自身类名前缀（{@code "<ns>."}，可直接用于 {@code startsWith} 过滤栈帧/方法）。
   * 判不出包根时返回空串，调用方据此跳过过滤而不是退化成匹配所有类。
   */
  public static String frameworkPrefix() {
    String prefix = frameworkPrefix;
    if (prefix == null) {
      String pkg = frameworkPackage();
      prefix = pkg.isEmpty() ? "" : pkg + ".";
      frameworkPrefix = prefix;
    }
    return prefix;
  }

  /**
   * 框架 core 类所在包的前缀（canonical 是 {@code "qing.albatross.core."}）。
   * 改名构建里 {@code core} 包段也会映射，所以不能写成
   * {@code frameworkPackage() + ".core."}。
   */
  public static String corePrefix() {
    String prefix = corePrefix;
    if (prefix == null) {
      String name = Albatross.class.getName();
      int dot = name.lastIndexOf('.');
      prefix = dot > 0 ? name.substring(0, dot + 1) : "";
      corePrefix = prefix;
    }
    return prefix;
  }


  /**
   * host-mode（宿主 App 进程里跑 guest App）的"身份" override：非 null 时
   * {@link #currentApplication()} / {@link #currentPackageName()} 优先返回它。
   *
   * <p>注意这两个 API 的实现不是 JNI 函数：{@code currentApplicationNative} 是
   * {@code ActivityThread.currentApplication/currentPackageName} 的 backup 槽，init 时被
   * native backup() 写入原始实现（backup 方法必须是 native）。所以 override 只能做在
   * Java 包装层，不能写进 native 槽。
   */
  private static volatile Application currentApplicationOverride;
  private static volatile String currentPackageNameOverride;
  private static volatile String currentProcessNameOverride;

  /**
   * 设置 guest Application（仅本进程生效，null = 回退到宿主）。
   *
   * <p>非空时先给 guest 补 base Context（未 attach 的 {@code new Application()} 会让框架
   * 排版路径 NPE，见 {@link #ensureGuestApplicationBaseContext}），再发布 override ——
   * 保证任何线程通过投影读到的 guest 都是"可用的 Application"。guest 实例本身不做替换
   * （引用恒等是投影契约）。
   */
  public static void setCurrentApplicationOverride(Application application) {
    if (application != null) {
      ensureGuestApplicationBaseContext(application);
    }
    currentApplicationOverride = application;
    if (application != null) {
      ActivityThreadIdentityH.ensureHookInstalled();
    }
  }

  /** 设置 guest 包名（仅本进程生效，null = 回退到宿主）。 */
  public static void setCurrentPackageNameOverride(String packageName) {
    currentPackageNameOverride = packageName;
  }

  /**
   * 设置 guest 进程名投影（仅本进程生效，null/空 = 回退宿主真值）。
   *
   * <p>消费点是 {@link ProcessH} 对 {@code android.os.Process.myProcessName()} 的 hook
   * （API 33+；首次设置非空值时才装钩，见 {@link ProcessH#ensureHookInstalled()}），
   * 以及 {@link ActivityThreadIdentityH} 对 {@code ActivityThread.currentProcessName()}
   * 的投影（有 App 的 SDK 会反射读它做 isMainProcess 判定，见该类注释）。
   * fail-open：未设/已清/装钩失败时，App 读到的都是宿主真值（等价今天行为）。
   *
   * <p>调用方约束：只在容器 guest 进程（INSTANCE/REMOTE 角色）调用；MANAGER/OTHER
   * 进程不得设置（Manager 自检读进程名，误设会误判）。
   * 本框架不感知角色，守卫在调用方。禁止用 {@code Process.setArgV0} 实现同类需求——
   * 那会改写 /proc/&lt;pid&gt;/cmdline，破坏宿主侧归属判定。
   */
  public static void setCurrentProcessNameOverride(String processName) {
    String name = processName == null || processName.isEmpty() ? null : processName;
    currentProcessNameOverride = name;
    if (name != null) {
      ProcessH.ensureHookInstalled();
      ActivityThreadIdentityH.ensureHookInstalled();
    }
  }

  /** 同时清掉 application / packageName / processName 三个 override（回到宿主身份）。 */
  public static void clearIdentityOverride() {
    currentApplicationOverride = null;
    currentPackageNameOverride = null;
    currentProcessNameOverride = null;
  }

  /** host 单测读取投影当前值（生产代码不要用）。 */
  static String peekProcessNameOverride() {
    return currentProcessNameOverride;
  }

  /** host 单测读取 Application override 当前值（生产代码不要用）。 */
  static Application peekApplicationOverride() {
    return currentApplicationOverride;
  }

  /** guest base Context 补失败只告警一次（每进程），避免每次 set 刷屏。 */
  private static volatile boolean guestBaseContextWarned;

  /**
   * 给未 attach 的 guest Application 补一个 base Context（{@code mBase == null} 时才补），
   * 让投影窗口内的 {@code getApplicationInfo()} / {@code getResources()} /
   * {@code getPackageName()} 可用。
   *
   * <p>为什么框架要管：身份投影把 {@code ActivityThread.currentApplication()} 换成 guest
   * Application 之后，系统自己的框架路径也会按"进程级 Application"读它 —— AOSP 15/16 的
   * {@code LineBreakConfig.getResolvedLineBreakStyle} 读
   * {@code currentApplication().getApplicationInfo().targetSdkVersion}。guest 若是
   * {@code new Application()}（{@code mBase == null}；真实容器的 guest 由
   * {@code LoadedApk.makeApplicationInner -> Application.attach(context)} 创建，本来就有
   * base），任何宿主 UI 的文本排版都会 NPE 打死进程。投影 API 的语义是"guest 成为当前
   * Application"，那它至少要满足 Application 的最基本约定：有一个 base Context。
   *
   * <p>base Context 的来源（按优先级）：
   * <ol>
   *   <li>投影前进程里真实 Application 的 base Context —— 优先 init 时备份的
   *       {@code currentApplicationNative}（宿主真值，不受 override 影响），未 init 时退
   *       反射 {@code ActivityThread.currentApplication()}。真实容器里
   *       {@code Application.attach()} 装的就是它；</li>
   *   <li>以上都拿不到时用 {@code ActivityThread.currentActivityThread()
   *       .getSystemContext()}（系统 ContextImpl，app 进程必有）。</li>
   * </ol>
   *
   * <p>补的动作就是反射调 {@code ContextWrapper.attachBaseContext(Context)}（protected，
   * public API）：AOSP 10/14/17 的 {@code Application.attach()} 里与 Context 相关的只有这一步
   * （另一句是记录 LoadedApk，Context 读口都不依赖它），子类 override 会按虚分派生效。
   * <b>绝不替换 guest 实例</b>。失败（没有可用来源 / 反射受限 / guest 自己的
   * {@code attachBaseContext} 抛异常）时保持 guest 原样并打一行 warn，不静默也不骗：
   * 之后 {@code getApplicationInfo()} 仍为 null，调用方可据此降级。
   *
   * <p>同类入口审计：本 override 族的其它读口（{@link #currentApplication()}、
   * {@link ActivityThreadIdentityH#currentApplication()}、{@code AppGlobals.getInitialApplication()}）
   * 都返回同一个 guest 引用，随这里补的 base 一起可用；{@code currentActivityThread()} 与
   * packageName/processName 投影不暴露 Application/Context，无需处理。
   */
  private static void ensureGuestApplicationBaseContext(Application application) {
    Context base = null;
    try {
      // ContextWrapper.getBaseContext() 就是读 mBase，公开 API，不需要反射字段
      base = application.getBaseContext();
    } catch (Throwable unavailable) {
      // 读不到按"没有 base"处理，下面补；补不出来会 warn
    }
    if (base != null)
      return;
    Context source = realApplicationBaseContext();
    if (source == null) {
      warnGuestBaseContextOnce("no usable base context source in this process", null);
      return;
    }
    Method attach = findAttachBaseContext(application.getClass());
    if (attach == null) {
      warnGuestBaseContextOnce(
          "attachBaseContext(Context) not found on " + application.getClass().getName(), null);
      return;
    }
    try {
      attach.invoke(application, source);
      log("ATAG/identity/guest-base-context attached guest=" + application.getClass().getName()
          + " source=" + source.getClass().getName() + " sourcePkg=" + packageNameOrUnknown(source));
    } catch (Throwable error) {
      // 并发下另一个线程可能刚补上：以最终状态为准，不误报失败
      try {
        if (application.getBaseContext() != null)
          return;
      } catch (Throwable ignore) {
      }
      warnGuestBaseContextOnce("attachBaseContext failed: " + error, error);
    }
  }

  /** 投影前进程里真实 Application 的 base Context；没有时退回系统 ContextImpl。 */
  private static Context realApplicationBaseContext() {
    Application real = realCurrentApplication();
    if (real != null) {
      try {
        Context base = real.getBaseContext();
        if (base != null)
          return base;
      } catch (Throwable ignored) {
      }
    }
    return systemContext();
  }

  /**
   * 宿主真实 Application（不受 identity override 影响）：优先 init 时备份的 native 槽，
   * 未 init / 槽不可用时反射 {@code ActivityThread.currentApplication()}（override 已生效时
   * 可能返回上一个 guest，其 base 同源、仍可作为补 context 的来源）。
   */
  private static Application realCurrentApplication() {
    if ((initStatus & STATUS_INIT_OK) != 0) {
      try {
        Application application = currentApplicationNative();
        if (application != null)
          return application;
      } catch (Throwable ignored) {
      }
    }
    try {
      Class<?> activityThread = Class.forName("android.app.ActivityThread");
      Method method = activityThread.getDeclaredMethod("currentApplication");
      method.setAccessible(true);
      return (Application) method.invoke(null);
    } catch (Throwable unavailable) {
      return null;
    }
  }

  /** {@code ActivityThread.getSystemContext()}（系统 ContextImpl；hidden 但 greylist）。 */
  private static Context systemContext() {
    try {
      Class<?> activityThread = Class.forName("android.app.ActivityThread");
      Method currentActivityThread = activityThread.getDeclaredMethod("currentActivityThread");
      currentActivityThread.setAccessible(true);
      Object thread = currentActivityThread.invoke(null);
      if (thread == null)
        return null;
      Method getSystemContext = activityThread.getDeclaredMethod("getSystemContext");
      getSystemContext.setAccessible(true);
      return (Context) getSystemContext.invoke(thread);
    } catch (Throwable unavailable) {
      return null;
    }
  }

  /**
   * {@code ContextWrapper.attachBaseContext(Context)}：protected public API，沿父类链找
   * （guest 子类可能自己 override，虚分派最终仍走子类实现）。
   */
  private static Method findAttachBaseContext(Class<?> guestClass) {
    for (Class<?> clazz = guestClass;
         clazz != null && clazz != Object.class;
         clazz = clazz.getSuperclass()) {
      try {
        Method method = clazz.getDeclaredMethod("attachBaseContext", Context.class);
        method.setAccessible(true);
        return method;
      } catch (NoSuchMethodException notHere) {
        // 继续沿父类找（声明在 ContextWrapper 上）
      } catch (Throwable unavailable) {
        return null;
      }
    }
    return null;
  }

  private static String packageNameOrUnknown(Context context) {
    try {
      return String.valueOf(context.getPackageName());
    } catch (Throwable unavailable) {
      return "?";
    }
  }

  private static void warnGuestBaseContextOnce(String reason, Throwable error) {
    if (guestBaseContextWarned)
      return;
    guestBaseContextWarned = true;
    String message = "ATAG/identity/guest-base-context warn: " + reason
        + " (guest Application keeps mBase=null; getApplicationInfo()/getResources() unavailable)";
    if (error == null)
      log(message);
    else
      log(message, error);
  }

  public static Application currentApplication() {
    Application application = currentApplicationOverride;
    if (application != null)
      return application;
    return currentApplicationNative();
  }

  public static String currentPackageName() {
    String packageName = currentPackageNameOverride;
    if (packageName != null)
      return packageName;
    return currentPackageNameNative();
  }

  /**
   * backup 槽：init 时 {@code backup(ActivityThread.currentApplication, $Image.currentApplication.method, ...)}
   * 会把原始实现写进来，所以必须是 native，且 {@code $Image} 的 @ByName 必须指向这个名字。
   *
   * <p>{@code @ByName} 默认 {@code onlyAnno=true}（只按 {@code @Alias} 匹配），所以这里必须带
   * 与 {@code @ByName} 值一致的 {@code @Alias}；改成普通命名会抛 NoSuchMethodException，
   * init 不检查 backup 返回值 → 之后调用 UnsatisfiedLinkError。
   */
  @Alias("currentApplicationNative")
  private static native Application currentApplicationNative();

  @Alias("currentPackageNameNative")
  private static native String currentPackageNameNative();


  /**
   * {@code android.os.Process.myProcessName()} 的 per-instance 投影 hook（有 App 在
   * SDK>=33 用它做主进程判定门；它是 {@code sArgV0} 的 Java 静态字段读，
   * 不是 /proc/cmdline 口径，投影 getter 不触碰该字段，也不改 /proc 视图）。
   *
   * <p>语义：{@link Albatross#currentProcessNameOverride} 非空 → 返回投影值；否则同名
   * 自调用 = backup（@StaticMethodHookBackup 把 hook 方法本身当 backup），即原实现的
   * {@code sArgV0} 读 —— fail-open，等价未装钩行为。装钩时机是惰性的：容器在 guest 进程
   * 首次调 {@link Albatross#setCurrentProcessNameOverride} 才装钩，MANAGER 等其它进程
   * 永不装钩（角色守卫的结构化实现）。
   *
   * <p>红线：不得改用 {@code Process.setArgV0}（会同步改写 /proc/&lt;pid&gt;/cmdline）。
   */
  static class ProcessH {

    static final int HOOK_NOT_TRIED = 0;
    static final int HOOK_INSTALLED = 1;
    static final int HOOK_FAILED = 2;

    static volatile int hookState = HOOK_NOT_TRIED;

    /**
     * 目标方法 API 33 才有（AOSP 33 新增）；minSdk=33 让低版本设备在扫描阶段直接
     * skip，不会因 NoSuchMethodException 走失败路径。方法名/签名必须与目标一致
     * （无参、返回 String），框架按同名同参在 android.os.Process 里精确匹配。
     */
    @StaticMethodHookBackup(minSdk = 33)
    public static String myProcessName() {
      String name = currentProcessNameOverride;
      if (name != null)
        return name;
      // fail-open：无投影时读原值（自调用在装钩后由框架分发到 backup）
      return myProcessName();
    }

    /**
     * 惰性装钩：只在 Albatross init 成功后装一次。失败标 degraded 并落日志，
     * 不抛出、不重复尝试（避免每次 set 都打一轮失败日志）；init 前调用则等下次
     * set 再试（容器契约要求 init 后才设置，这里是防御）。
     */
    static void ensureHookInstalled() {
      if (hookState == HOOK_INSTALLED || hookState == HOOK_FAILED)
        return;
      if (Build.VERSION.SDK_INT < 33) {
        hookState = HOOK_FAILED;
        log("ATAG/identity/skip android.os.Process.myProcessName sdk=" + Build.VERSION.SDK_INT + " <33, projection unavailable");
        return;
      }
      if ((initStatus & STATUS_INIT_OK) == 0) {
        log("ATAG/identity/skip android.os.Process.myProcessName albatross not initialized, retry on next set");
        return;
      }
      synchronized (ProcessH.class) {
        if (hookState != HOOK_NOT_TRIED)
          return;
        try {
          int r = hookClass(ProcessH.class, Process.class);
          if (r > 0) {
            hookState = HOOK_INSTALLED;
            log("ATAG/identity/install android.os.Process.myProcessName hooks=" + r);
          } else {
            hookState = HOOK_FAILED;
            log("ATAG/identity/install android.os.Process.myProcessName degraded: hookClass -> " + r);
          }
        } catch (Throwable t) {
          hookState = HOOK_FAILED;
          log("ATAG/identity/install android.os.Process.myProcessName degraded", t);
        }
      }
    }

    /** host 单测读取装钩状态（生产代码不要用）。 */
    static int hookStateForTest() {
      return hookState;
    }
  }

  /**
   * {@code android.app.ActivityThread} 两个静态身份读口的 per-instance 投影 hook
   * （身份投影的读路径实现）：
   *
   * <ul>
   *   <li>{@code currentProcessName()}：有 App 的 SDK 会反射读它做
   *       isMainProcess 判定（{@code getDeclaredMethod("currentProcessName").invoke(null)}
   *       + {@code contains(":")}），在容器里读到宿主槽名 {@code host:pN} → 判非主进程 →
   *       不写自己的 Application holder → 之后读 holder 抛
   *       {@code IllegalStateException: Application has not init}。
   *       {@link #currentProcessNameOverride} 非空时返回投影值后，该判定恢复与真机一致。
   *       同一 hook 覆盖 {@code Application.getProcessName()}（AOSP33+ 委托到本方法，
   *       ActivityThread.java:2558/Application.java:336）。</li>
   *   <li>{@code currentApplication()}：{@code mInitialApplication} 的静态读口
   *       （{@code AppGlobals.getInitialApplication()} 同路径）。override 非空返回 guest
   *       Application——读路径投影达成"guest 拿到 guest"的效果，<b>不写</b>
   *       {@code mInitialApplication} 字段（AMS 归属红线）；{@code mBoundApplication}
   *       字段同样零改动（Instrumentation 断言依赖）。</li>
   * </ul>
   *
   * <p>语义与 {@link ProcessH} 同构：override 非空 → 返回投影；否则回落原实现
   * （fail-open，原实现读 {@code mBoundApplication.processName}/{@code mInitialApplication}；
   * {@code currentProcessName} 拆分为 {@code @StaticMethodHook} + 独立
   * {@code @StaticMethodBackup currentProcessName$Backup()}，{@code currentApplication}
   * 维持 {@code @StaticMethodHookBackup} 同名自调用 = backup）。惰性装钩：容器首次设置
   * 非空 override 才装钩，MANAGER 等其它进程永不装钩（角色守卫的结构化实现）。
   *
   * <p>与 init 的关系：{@link ActivityThreadH} 在 init 事务里已对 ActivityThread 装过
   * currentActivityThread/getInstrumentation 等钩；本类是第二次独立 hookClass 轮次，
   * 只覆盖这两个方法，装钩发生在 init 之后（惰性触发），不进 init 路径。
   * Albatross 自己的 native 槽（{@link #currentApplicationNative}/
   * {@link #currentProcessNameNative}，即 {@code @Alias("currentProcessNameNative")}）
   * 在 init 时备份原实现；本钩子装上后，{@code Albatross.currentProcessName()} 改走
   * {@code currentProcessName$Backup()} 避开 boot-AOT inline hook 补丁（如 API 28），
   * 容器内部读 {@code Albatross.currentApplication()} 包装层的语义也不受影响（包装层
   * 优先 override，native 槽兜底宿主真值）。
   *
   * <p>本进程内受影响的其余读者（AOSP34 实测）：{@code Application.getProcessName()}、
   * {@code ImeTracker}（IME trace 的 component 日志标签）、{@code AppGlobals}；
   * ActivityThread 内部身份判定全部直读 {@code mBoundApplication} 字段，不经这两个静态
   * 读口，AMS 归属（ProcessRecord）不受影响。
   */
  static class ActivityThreadIdentityH {

    static final int HOOK_NOT_TRIED = 0;
    static final int HOOK_INSTALLED = 1;
    static final int HOOK_FAILED = 2;

    static volatile int hookState = HOOK_NOT_TRIED;

    @StaticMethodBackup
    static native String currentProcessName$Backup();

    /**
     * 方法名/签名必须与目标一致（无参、返回 String），框架按同名同参在
     * android.app.ActivityThread 里精确匹配；hidden API（@UnsupportedAppUsage），
     * 反射调用同样走被 hook 的 ART 入口（实测有 SDK 就是反射读）。
     */
    @StaticMethodHook
    public static String currentProcessName() {
      String name = currentProcessNameOverride;
      if (name != null)
        return name;
      // fail-open：无投影时读原值
      return currentProcessName$Backup();
    }

    @StaticMethodHookBackup
    public static Application currentApplication() {
      Application application = currentApplicationOverride;
      if (application != null)
        // guest 的 base Context 已在 setCurrentApplicationOverride 里补齐：这里的读口也被
        // 框架自己消费（AOSP 15/16 LineBreakConfig 读 getApplicationInfo()），未 attach 会 NPE
        return application;
      // fail-open：无投影时读原值
      return currentApplication();
    }

    /**
     * 惰性装钩：只在 Albatross init 成功后装一次（两个读口一起装，一个 hookClass 轮次）。
     * 失败标 degraded 并落日志，不抛出、不重复尝试；init 前调用则等下次 set 再试。
     */
    static void ensureHookInstalled() {
      if (hookState == HOOK_INSTALLED || hookState == HOOK_FAILED)
        return;
      if ((initStatus & STATUS_INIT_OK) == 0) {
        log("ATAG/identity/skip android.app.ActivityThread identity projection albatross not initialized, retry on next set");
        return;
      }
      synchronized (ActivityThreadIdentityH.class) {
        if (hookState != HOOK_NOT_TRIED)
          return;
        try {
          Class<?> activityThread = Class.forName("android.app.ActivityThread");
          int r = hookClass(ActivityThreadIdentityH.class, activityThread);
          if (r > 0) {
            hookState = HOOK_INSTALLED;
            log("ATAG/identity/install android.app.ActivityThread.currentProcessName+currentApplication hooks=" + r);
          } else {
            hookState = HOOK_FAILED;
            log("ATAG/identity/install android.app.ActivityThread.currentProcessName+currentApplication degraded: hookClass -> " + r);
          }
        } catch (Throwable t) {
          hookState = HOOK_FAILED;
          log("ATAG/identity/install android.app.ActivityThread.currentProcessName+currentApplication degraded", t);
        }
      }
    }

    /** host 单测读取装钩状态（生产代码不要用）。 */
    static int hookStateForTest() {
      return hookState;
    }
  }


  @Alias("currentProcessNameNative")
  private native static String currentProcessNameNative();

  /**
   * 返回宿主真进程名（不受 {@link #setCurrentProcessNameOverride} 投影影响）。
   * 当 {@link ActivityThreadIdentityH} 对 boot AOT 入口装了 inline hook 时（如 API 28），
   * init 期早先备份的 {@link #currentProcessNameNative} 仍指向被补丁过的 AOT 入口，
   * 因此装钩后改走本次 hook 配套的 {@code currentProcessName$Backup()} 读原实现。
   */
  public static String currentProcessName() {
    if (ActivityThreadIdentityH.hookState == ActivityThreadIdentityH.HOOK_INSTALLED) {
      return ActivityThreadIdentityH.currentProcessName$Backup();
    }
    return currentProcessNameNative();
  }

  public static native String methodToString(Member member);


  /**
   * {@code android.app.LoadedApk} 的镜像。
   * <p>
   * 字段用 {@link FieldDef}（运行期反射读）而不是 {@code @FieldRef}：镜像字段的偏移是运行期改写
   * 的，被 AOT 编译过的读取方会在 dex2oat 时把偏移烤进机器码，运行期改写无效（读成目标对象里
   * 别的字段）。
   * <p>
   * 本类同时是 {@code @FuzzyMatch} 参数类型（app_agent 的 ContextImpl.createAppContext 用它），
   * 靠 {@code checkTargetClass} 作为依赖被 {@code hookClass} 绑定，所以不需要自己 hook。
   */
  @TargetClass
  public static final class LoadedApk {
    public static FieldDef<ApplicationInfo> mApplicationInfo;
  }

  /** {@code android.app.ActivityThread$AppBindData} 的镜像，字段走 {@link FieldDef}（同 {@link LoadedApk}）。 */
  @TargetClass
  public static final class AppBindData {
    public static FieldDef<LoadedApk> info;

    public static FieldDef<ApplicationInfo> appInfo;
  }


  @TargetClass(className = "android.app.ActivityThread", targetExec = DO_NOTHING)
  public static class ActivityThreadH {

    @MethodBackup
    private native Instrumentation getInstrumentation();

    @StaticMethodBackup
    public native static ActivityThreadH currentActivityThread();

    @StaticMethodBackup
    public native static String currentOpPackageName();

    @MethodBackup
    private native Handler getHandler();

    @MethodBackup
    private native String getProfileFilePath();

    public static FieldDef<AppBindData> mBoundApplication;


  }

  public static Instrumentation currentInstrumentation() {
    return ActivityThreadH.currentActivityThread().getInstrumentation();
  }

  public static Handler getMainHandler() {
    return ActivityThreadH.currentActivityThread().getHandler();
  }

  /**
   * 没有 ActivityThread 的进程（load_jvm 之后的纯原生进程、无 Activity 的宿主）里
   * currentActivityThread() 是 null，getMainHandler() 会直接 NPE。这里按"没有主线程
   * handler"返回 null，调用方自行降级（延迟回调跳过或立即执行）。
   */
  public static Handler mainHandlerOrNull() {
    ActivityThreadH activityThread = ActivityThreadH.currentActivityThread();
    return activityThread != null ? activityThread.getHandler() : null;
  }

  public static String getProfileFilePath() {
    return ActivityThreadH.currentActivityThread().getProfileFilePath();
  }


  public static boolean syncAppClassLoader() {
    appendLoader(Albatross.class.getClassLoader());
    Application application = currentApplication();
    if (application == null)
      return false;
    if (application.getClass().getName().startsWith("android.app.")) {
      Context context = application.getBaseContext();
      return false;
    } else {
      ClassLoader classLoader = application.getClassLoader();
      return appendLoader(classLoader);
    }
  }

  private static native int syncClassLoader();

  public static Class<?> findClass(String[] className) {
    for (String clzName : className) {
      Class<?> clz = findClass(clzName);
      if (clz != null)
        return clz;
    }
    return null;
  }

  /**
   * 按名字在**给定 loader** 上解析；解析不到时退回 app 自己的 loader、最后退回
   * 「classLoaderList 里第一个能解析出它的 loader」。
   *
   * <p>为什么要有这个兜底：零 ClassLoader 装载（Route A）把 agent/插件类 define 进
   * 一个既有 loader（app 进程默认 system CL），它**不在 app 类的委托链上游**（旧实现
   * 里 agent loader 是 app loader 的子 loader，父委派天然能看见 app 类）。所以凡是
   * "显式把某个 loader 传进来"的解析路径都要有后备：
   * <ul>
   *   <li>{@code FLAG_LOADER_FROM_CALLER}（init 位 0x4）下 {@code hookClass(hooker)} 用
   *       caller 的 loader —— 对插件就是插件自己的 loader；</li>
   *   <li>插件/宿主显式调 {@code hookClass(hooker, loader, ...)} / {@code hookObject}；</li>
   *   <li>直接调 {@code Albatross.findClass(name, loader)} 的代码。</li>
   * </ul>
   *
   * <p>**默认路径不受影响**：{@code loaderFromCaller} 默认 false，{@code hookClass(hooker)}
   * 传 {@code loader=null}，注解里的名字走单参 {@link #findClass(String)}（遍历
   * classLoaderList），本来就能命中 app loader。这个兜底只在"给定 loader 解析不到"时
   * 才扩，不改变正常路径的选择。
   */
  public static Class<?> findClass(String[] className, ClassLoader loader) {
    for (String clzName : className) {
      try {
        return loader.loadClass(clzName);
      } catch (ClassNotFoundException ignore) {
      }
    }
    ClassLoader appLoader = applicationClassLoader();
    if (appLoader != null && appLoader != loader) {
      for (String clzName : className) {
        try {
          return appLoader.loadClass(clzName);
        } catch (ClassNotFoundException ignore) {
        } catch (Throwable ignore) {
        }
      }
    }
    for (String clzName : className) {
      Class<?> clz = findClass(clzName);
      if (clz != null)
        return clz;
    }
    return null;
  }

  public static Class<?> findClass(String className) {
    try {
      for (ClassLoader classLoader : classLoaderList) {
        try {
          return classLoader.loadClass(className);
        } catch (ClassNotFoundException ignore) {
        } catch (Throwable throwable) {
          Albatross.log("find class err：" + className, throwable);
        }
      }
    } catch (ConcurrentModificationException m) {
      for (ClassLoader classLoader : classLoaderList.toArray(new ClassLoader[0])) {
        try {
          return classLoader.loadClass(className);
        } catch (ClassNotFoundException ignore) {
          // Expected, continue to next loader
        } catch (Throwable throwable) {
          Albatross.log("find class err：" + className, throwable);
        }
      }
    }
    return null;
  }

  public static Class<?> findClassFromApplication(String className) {
    Application application = currentApplication();
    if (application != null) {
      try {
        return application.getClassLoader().loadClass(className);
      } catch (ClassNotFoundException e) {
      } catch (Throwable throwable) {
        Albatross.log("find class err：" + className, throwable);
      }
    } else {
      try {
        return Class.forName(className);
      } catch (ClassNotFoundException e) {
      }
    }
    return null;
  }

  synchronized static native boolean registerPropertyNative(String prop, String value);

  public synchronized static native boolean drmSet(byte[] value);

  public static native Method findMethod(Class<?> clz, Class<?>[] argTypes, int isStatic);

  public static native Method[] getDeclaredMethods(Class<?> clz, int isStatic);

  private native static boolean addPendingHookNative(String clsName, Class<?> hookClass);

  private native static boolean removePendingHookNative(String clsName);

  public native static long getObjectAddress(Object object);

  public native static ClassLoader loadMemoryDexClassLoader(String dexPath, String librarySearchPath, ClassLoader parent, String mapName);

  /**
   * 零 ClassLoader 装载（Route A）：把 dex 里的类按依赖拓扑序 define 进**既有**的
   * 目标 loader（app 的 LoadedApk loader），不新建 ClassLoader、不改 dexElements。
   *
   * @return 0 = 成功（可能部分类失败，详见 log）；1 = 同内容已定义（幂等）；
   * 2 = 同路径内容变了、类名已钉在旧 Class 上（必须重启进程）；<0 = 失败
   */
  public native static int definePluginDex(String dexPath);

  /** 该 dex 路径已 define 的类名（点分）；没有登记返回 null。插件卸载按类卸钩用。 */
  public native static String[] getDefinedDexClassNames(String dexPath);

  /**
   * 已装载 dex 的 location 对账表（反 {@code Anonymous-DexFile@} 枚举指纹的验收判据）。
   *
   * <p>每行 {@code role|path|location|dexcache_ok|status}：{@code role} 是
   * {@code agent}/{@code plugin}；改名成功时 {@code location} 是装载时换成的新名字
   * （两份副本都改过并回读确认），{@code debug.albatross.dexloc=0} 时是原始的
   * {@code Anonymous-DexFile@<checksum>}。零 ClassLoader 装载：改名直接写进
   * 既有 loader 的 DexCache.location，不新建 loader。
   */
  public native static String[] getDefinedDexLocations();

  /** DexCache.location 那半的待补写清单（每行 {@code className|location}）。 */
  private native static String[] getPendingDexLocations();

  /** 补写成功后的回执（native 据此把该 dex 记为已同步）。 */
  private native static void markDexLocationCached(String className, String location);

  /**
   * 把装载时没能写的 {@code DexCache.location} 补上。
   *
   * <p>为什么必须分两步：agent dex 的 define 早于 {@code Class::Init}
   * （{@code Class.dexCache} 的偏移要等它探测），而且 {@code DexCache.location}
   * 是 Java 引用字段——debuggable app 的 CheckJNI 下把裸 mirror 指针当 jobject 写会
   * 直接 abort。所以 native 只改 {@code art::DexFile::location_}，这一半在这里用
   * 反射补（框架已把 hidden-API 豁免开到 allow-all）。幂等，返回本次补上的条数。
   */
  public static int syncDexCacheLocations() {
    String[] pending;
    try {
      pending = getPendingDexLocations();
    } catch (Throwable e) {
      // 老 native 库没有这两个方法：按"没有待补写"降级
      return 0;
    }
    if (pending == null || pending.length == 0) {
      log("syncDexCacheLocations: no pending dex location");
      return 0;
    }
    int done = 0;
    for (String line : pending) {
      if (line == null)
        continue;
      int bar = line.indexOf('|');
      if (bar <= 0 || bar + 1 >= line.length())
        continue;
      String className = line.substring(0, bar);
      String location = line.substring(bar + 1);
      Class<?> cls;
      try {
        cls = Class.forName(className, false, Albatross.class.getClassLoader());
      } catch (Throwable e) {
        continue;   // 这个候选类名解析不出来：换下一个
      }
      if (!applyDexCacheLocation(cls, location))
        continue;
      try {
        markDexLocationCached(className, location);
      } catch (Throwable ignore) {
      }
      done++;
    }
    return done;
  }

  /**
   * 写 {@code DexCache.location} 并回读确认。
   *
   * <p>优先用框架自己绑定的 {@link ClassH#dexCache} / {@link DexCacheH#location}：
   * 那两个字段 {@code FieldDef} 由 {@code hookClassInternal(ClassH.class, ...)} 绑定
   * （绑定成功后字段才在反射里可见——隐藏字段在绑定前 {@code getDeclaredField}
   * 直接 NoSuchFieldException，实测于 A10 模拟器）。绑定还没发生时退化为直接反射。
   */
  private static boolean applyDexCacheLocation(Class<?> cls, String location) {
    Object dexCache;
    try {
      if (ClassH.dexCache != null)
        dexCache = ClassH.dexCache.get(cls);
      else {
        Field field = Class.class.getDeclaredField("dexCache");
        field.setAccessible(true);
        dexCache = field.get(cls);
      }
    } catch (Throwable e) {
      return false;
    }
    if (dexCache == null)
      return false;
    try {
      if (DexCacheH.location != null) {
        if (!DexCacheH.location.set(dexCache, location))
          return false;
        return location.equals(DexCacheH.location.get(dexCache));
      }
      Field field = dexCache.getClass().getDeclaredField("location");
      field.setAccessible(true);
      field.set(dexCache, location);
      return location.equals(field.get(dexCache));
    } catch (Throwable e) {
      log("applyDexCacheLocation(" + cls + ") failed", e);
      return false;
    }
  }

  private static boolean addPendingHook(String clsName, Class<?> hookClass) {
    /* 原子登记：并发 hookClass（不同线程）时只有一个能把名字写进表并通知 native。 */
    if (pendingMap.putIfAbsent(clsName, hookClass) != null)
      return false;
    addPendingHookNative(clsName, hookClass);
    return true;
  }

  /** 撤掉某个 hooker 的 pending 登记（只清指向它自己的条目，不误伤同名类的其它 hooker）。 */
  private static void removePendingHook(TargetClass annotation, Class<?> hooker) {
    if (pendingMap == null)
      return;
    for (String className : annotation.className()) {
      if (pendingMap.get(className) == hooker) {
        pendingMap.remove(className);
        /* native 侧也要清：否则这个名字会让进程里每次类初始化都白算一次
         * PrettyDescriptor + 查表（类名永远不会再初始化时尤其明显）。 */
        removePendingHookNative(className);
      }
    }
  }

  static Map<String, Class<?>> pendingMap;

  /** 正在激活的类名：同一次类初始化可能从两条触发点、或从多个等待线程并发进来，只有第一个能继续。 */
  static Set<String> pendingActivating;


  /* native 类初始化回调进来装 pending hook。触发点两处、都在初始化线程上：
   *  1. ClassLinker::InitializeClass 尾（Android 15+ 的主力，15 起 Fixup 调用点被 LTO 内联）；
   *  2. FixupStaticTrampolines 尾（≤14 的可见化 flush 路径）。
   * 两条可能先后/并发进来，native 侧已原子摘走登记，这里再用 pendingActivating 兜一层。
   */
  @Alias("onClassInit")
  private static boolean onClassInit(Class<?> targetClass) {
    if (pendingMap == null || pendingActivating == null)
      return false;
    String className = targetClass.getName();
    Class<?> hookClass = pendingMap.get(className);
    if (hookClass == null)
      return false;
    if (!pendingActivating.add(className))
      return false;               // 同一类的另一次激活已经在进行，装钩由它负责
    try {
      if (!isHooked(hookClass)) {
        /* 待装钩期间已被 unhook（pending 被取消）：不能把它装回去。 */
        TargetClass annotation = hookClass.getAnnotation(TargetClass.class);
        if (annotation != null)
          removePendingHook(annotation, hookClass);
        return false;
      }
      boolean result;
      try {
        int count = hookClass(hookClass, targetClass.getClassLoader(), targetClass, null);
        if (count > 0) {
          result = true;
        } else {
          result = false;
          log("pendingHook: activate " + className + " -> " + count + "（未安装 hook）");
        }
      } catch (Throwable t) {
        /* 本方法跑在 ART 内部（类初始化回调）里，异常不能逃逸到 JNI 边界：留在
         * 线程上的 pending exception 会在下一次 JNI 调用时以意外方式抛出。 */
        log("pendingHook: activate " + className + " failed", t);
        result = false;
      }
      return result;
    } finally {
      pendingActivating.remove(className);
      TargetClass annotation = hookClass.getAnnotation(TargetClass.class);
      if (annotation != null) {
        for (String name : annotation.className()) {
          pendingMap.remove(name);
          removePendingHookNative(name);
        }
      }
    }
  }

}
