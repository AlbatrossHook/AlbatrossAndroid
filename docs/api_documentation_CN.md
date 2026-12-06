# Albatross API 文档

**版本：4.0.0**

---

## 目录

1. [常量](#常量)
2. [初始化与配置](#初始化与配置)
3. [Hook操作](#hook操作)
4. [类与方法处理](#类与方法处理)
5. [字段操作](#字段操作)
6. [事务管理](#事务管理)
7. [指令Hook](#指令hook)
8. [动态方法Hook](#动态方法hook)
9. [工具方法](#工具方法)
10. [Native Hook (3.6.0+, extended in 4.0.0)](#native-hook-360-extended-in-400)
11. [4.0.0 新增内容](#400-新增内容)
12. [使用示例](#使用示例)

---

## 常量

### 架构标识符
```java
public static final int kArm = 1;        // ARMv7架构
public static final int kArm64 = 2;       // ARMv8/ARM64架构
public static final int kX86 = 3;         // x86架构
public static final int kX86_64 = 4;      // x86_64架构
```

### 字段标志
```java
public static final int FLAG_FIELD_BACKUP_INSTANCE = 0x40;  // 启用实例字段备份
public static final int FLAG_FIELD_BACKUP_STATIC = 0x80;    // 启用静态字段备份
public static final int FLAG_FIELD_BACKUP_BAN = 0x100;      // 禁用字段备份
public static final int FLAG_FIELD_DISABLED = 0x200;        // 字段功能禁用
public static final int FLAG_FIELD_INVALID = FLAG_FIELD_BACKUP_BAN | FLAG_FIELD_DISABLED;
```

### 操作标志
```java
public static final int FLAG_INIT_CLASS = 0x1;           // 强制类初始化
public static final int FLAG_DEBUG = 0x2;                // 调试模式
public static final int FLAG_LOADER_FROM_CALLER = 0x4;   // 使用调用者的类加载器
public static final int FLAG_DISABLE_JIT = 0x8;          // 禁用JIT编译
public static final int FLAG_SUSPEND_VM = 0x10;          // 操作期间挂起VM
public static final int FLAG_NO_COMPILE = 0x20;          // 禁用编译
public static final int FLAG_DISABLE_LOG = 0x400;        // 禁用日志
public static final int FLAG_INJECT = 0x800;             // 注入模式
public static final int FLAG_INIT_RPC = 0x1000;          // 初始化RPC
public static final int FLAG_CALL_CHAIN = 0x2000;        // 调用链模式
public static final int FLAG_ANTI_DETECTION = 0x4000;     // 反检测
public static final int FLAG_INTERPRETER = 0x8000;        // 解释器模式（禁用编译，强制解释执行）
```

### 状态常量
```java
public final static int STATUS_INIT_OK = 1;      // 初始化成功
public final static int STATUS_DISABLED = 2;     // 已禁用
public final static int STATUS_NOT_INIT = 4;     // 未初始化
public final static int STATUS_INIT_FAIL = 8;    // 初始化失败
```

### 搜索标志
```java
public static final int SEARCH_STATIC = 1;       // 搜索静态方法
public static final int SEARCH_INSTANCE = 2;     // 搜索实例方法
public static final int SEARCH_ALL = SEARCH_STATIC | SEARCH_INSTANCE;  // 搜索所有方法
```

---

## 初始化与配置

### `init`
```java
public static boolean init(int flags);
```
**功能**: 初始化Albatross框架  
**参数**:
- `flags`: 初始化标志位组合  
**返回**: `true` 如果初始化成功，否则 `false`

### `loadLibrary`
```java
public static boolean loadLibrary(String library);
public static boolean loadLibrary(String library, int loadFlags);
```
**功能**: 加载本地库并初始化Albatross  
**参数**:
- `library`: 要加载的本地库名称
- `loadFlags`: 加载标志位组合  
**返回**: `true` 如果Albatross初始化成功

### `initRpcClass`
```java
public native static boolean initRpcClass(Class<?> clz);
```
**功能**: 初始化RPC类  
**参数**:
- `clz`: 需要RPC初始化的类  
**返回**: `true` 如果成功，否则 `false`

### `supportFeatures`
```java
public static String supportFeatures();
```
**功能**: 获取当前支持的功能列表  
**返回**: 支持的功能字符串，如 "jit,aot,instruction"

---

## Hook操作

### `backupAndHook`
```java
public static boolean backupAndHook(Member target, Method hook, Method backup) throws AlbatrossException;
```
**功能**: 备份并Hook一个方法  
**参数**:
- `target`: 目标方法或构造函数
- `hook`: Hook方法
- `backup`: 备份方法（可为null）  
**返回**: `true` 如果成功  
**抛出**: `AlbatrossException` 如果失败

### `backup`
```java
public static boolean backup(Member target, Method backup) throws AlbatrossException;
```
**功能**: 创建方法备份而不Hook  
**参数**:
- `target`: 目标方法或构造函数
- `backup`: 备份方法  
**返回**: `true` 如果成功

### `replace`
```java
public static boolean replace(Member target, Method hook) throws AlbatrossException;
```
**功能**: 替换方法而不创建备份  
**参数**:
- `target`: 目标方法或构造函数
- `hook`: 替换方法  
**返回**: `true` 如果成功

### `hookClass`
```java
public static int hookClass() throws AlbatrossErr;                                    // 以调用者类为Hooker
public static int hookClass(Class<?> hooker) throws AlbatrossErr;
public static int hookClass(Class<?> hooker, Class<?> defaultClass) throws AlbatrossErr;
public static int hookObject(Class<?> hooker, Object instance) throws AlbatrossErr;
public static int hookClass(Class<?> hooker, ClassLoader loader, Class<?> defaultClass, Object instance) throws AlbatrossErr;
```
**功能**: 应用Hooker类中定义的所有Hook  
**参数**:
- `hooker`: Hooker类
- `defaultClass`: 默认目标类
- `loader`: 类加载器
- `instance`: 目标实例  
**返回**: 成功Hook的数量（失败时返回 `REDUNDANT_ELEMENT`）

### `unhookClass` / `unhookMethod`
```java
public static int unhookClass(Class<?> hooker) throws AlbatrossErr;
public static int unhookClass(Class<?> hooker, Class<?> targetClass);
public static boolean unhookMethod(Member target, Method hook, Method backup);
```
**功能**: 撤销类或方法的Hook

### `convert`
```java
public static native <T> T convert(Object object, Class<T> hooker);
```
**功能**: 将对象转换为Hooker类型以进行方法/字段访问

---

## 类与方法处理

### `isCompiled`
```java
public static boolean isCompiled(Method method);
```
**功能**: 检查方法是否已编译为机器码

### `compileClass`
```java
public static int compileClass(Class<?> clazz, int compileOption);
```
**功能**: 使用指定编译策略编译类

### `compileMethod`
```java
public static boolean compileMethod(Member method);
```
**功能**: 将特定方法编译为机器码

### `setMethodExecMode`
```java
public static boolean setMethodExecMode(Member method, int execMode);
```
**功能**: 设置方法的执行模式

### `setExecConfiguration`
```java
public static void setExecConfiguration(int targetExecMode, int hookerExecMode);
public static void setExecConfiguration(int targetExecMode, int hookerExecMode, int hookerBackupExec);
```
**功能**: 设置执行配置  
**参数**:
- `targetExecMode`: 目标方法执行模式
- `hookerExecMode`: Hooker方法执行模式
- `hookerBackupExec`: Hooker备份方法执行模式

### `compileClassByAnnotation` / `setInlineMaxCodeUnits` / `getMethodCodeSize` / `getMethodHookCount`
```java
public static int compileClassByAnnotation(Class<?> clazz, int compileOption);
public static void setInlineMaxCodeUnits(int n);
public static native int getMethodCodeSize(Member method);
public static native int getMethodHookCount(Member method);
```
**功能**: 按注解编译类、设置内联上限、查询方法代码大小/Hook数量

### `decompileAll` / `decompileMethod` / `addDecompileMethod` / `preventMethodInlining`
```java
public static native void decompileAll();                                    // 反编译所有方法
public static native boolean decompileMethod(Member method, boolean allowInline);
public static boolean addDecompileMethod(Member caller, Member target, int depth);
public static int[] preventMethodInlining(Member target);                     // 返回 {发现数, 入队数}
public static int getInlineMaxCodeUnits();
public static void setInlinePreventScope(int scope);                          // INLINE_PREVENT_SCOPE_FULL / _LOADED_ONLY
public static int getMethodEntryKind(Member method);                          // ENTRY_INTERPRETER / ENTRY_AOT / ENTRY_JIT / ...
public static int getJitInlineGate();                                         // 编译期内联门槛的符号解析位图
public static void setInlinePreventAsync(boolean async);                       // 调用方发现改为后台线程执行
public static boolean isInlinePreventAsync();
public static void flushInlinePrevent();                                       // 等异步发现队列排空
public static int[] getInlinePreventStats();                                   // {cookieOk, cookieUnavailable, indexBuilt, indexQueries}
public static void setForceNoDexCookie(boolean force);                         // 测试/诊断：强制走逐类枚举回退路径
public static boolean isFrameworkAot();                                       // 框架自身是否被 AOT 编译（embedded + pm compile）
```
**功能**: 反编译与防止内联。装钩时框架会自动找出"可能已经把目标方法内联进去"的调用方，把它们反编译回解释器 —— 已经写进 AOT/JIT 代码里的内联副本只能这样消除（ART 的 Deoptimize 只改目标方法自己的入口）。阈值默认 32（等于 ART 编译器的内联上限），设 0 可关闭该行为；`setInlinePreventScope(INLINE_PREVENT_SCOPE_LOADED_ONLY)` 只扫已加载的类（更快，但会漏掉还没加载的调用方）。`getMethodEntryKind` / `getJitInlineGate` 用于自检方法当前入口种类与编译期内联门槛是否装上了。

**异步发现**：`setInlinePreventAsync(true)` 后，"找出可能内联了目标的调用方并反编译"改在后台线程做，装钩调用立即返回 —— 装钩本身仍然同步生效（入口已换、未来的内联已被挡住），异步补的只是撤销**装钩前已存在**的内联副本，因此有一个"副本还活着"的窗口；需要确定性时调用 `flushInlinePrevent()` 等队列排空。大 app 上 launch/attach 期间装几十个钩时建议开启（否则调用方发现会把初始化 RPC 拖超时）。

**诊断**：`getInlinePreventStats()` 返回 `{cookieOk, cookieUnavailable, indexBuilt, indexQueries}`。`cookieUnavailable` 应恒为 0（Android 10+）；不为 0 说明 dex cookie 解析退化、发现走了"逐类枚举"的慢路径。`setForceNoDexCookie(true)` 只用于测试，强制走那条回退路径。

**`isFrameworkAot()`**：为 true 表示框架自己的类被 AOT 编译了（把框架打进 APK 再 `pm compile` 的形态）。镜像类（`@FieldRef`）的字段偏移是初始化时改写的，AOT 代码里的字段访问偏移在编译期就固定了，运行期改写无效 ⇒ 这类形态下依赖镜像字段的功能（含调用方发现）不可用；正常注入的 agent dex 不会 AOT，恒为 false。依赖镜像字段的回归用例应据此 skip。

### `disableCompileBackupCall`
```java
public static void disableCompileBackupCall();
```
**功能**: 禁用备份方法调用的编译

---

## 字段操作

### `backupField`
```java
public static boolean backupField(Field target, Field backup) throws FieldException, AlbatrossErr;
```
**功能**: 创建字段实现的备份

### `isFieldEnable`
```java
public static boolean isFieldEnable();
```
**功能**: 检查字段Hook是否启用（最低支持 Android 8.0 / API 26，默认启用；可通过 `disableFieldBackup()` 关闭）

### 字段备份控制
```java
public static void disableFieldBackup();  // 禁用字段备份
public static void enableAlbatross();     // 重新启用框架
public static void disableAlbatross();    // 禁用整个框架
```

---

## 事务管理

### `transactionBegin`
```java
public static int transactionBegin();
public static synchronized native int transactionBegin(boolean disableHidden);
```
**功能**: 开始Hook事务，用于批量处理

### `transactionEnd`
```java
public static int transactionEnd(boolean doTask);
public static int transactionEnd(boolean doTask, boolean suspendVM);
```
**功能**: 提交或回滚事务  
**参数**:
- `doTask`: 执行待处理的Hook
- `suspendVM`: 操作期间挂起VM

### `transactionLevel`
```java
public static synchronized native int transactionLevel();
```
**功能**: 返回当前事务嵌套级别

---

## 指令Hook

### `hookInstruction`
```java
public static boolean hookInstruction(Member member, int dexPc, InstructionListener listener);
public static boolean hookInstruction(Member member, int minDexPc, int maxDexPc, InstructionListener listener);
public static boolean hookInstruction(Member member, int minDexPc, int maxDexPc, InstructionListener listener, int compile);
```
**功能**: Hook方法指令执行，指令进入监听范围时触发回调  
**参数**:
- `member`: 目标方法
- `minDexPc`/`maxDexPc`: DEX PC范围
- `listener`: `InstructionListener` 指令回调（`onEnter`/`onReturn`，可通过 `invocationContext` 读写寄存器）
- `compile`: 编译选项  
**返回**: `true` 如果Hook成功  
**说明**: 首次调用时会自动初始化指令Hook（`insHookInit`）。取消Hook调用 `listener.unHook()`

### `insHookInit`
```java
public static void insHookInit();
```
**功能**: 手动初始化指令Hook（一般无需调用，`hookInstruction` 会自动初始化）

---

## 动态方法Hook

### `hookMethod`
```java
public static MethodCallHook hookMethod(Member member, MethodHookCallback callback);
```
**功能**: 动态方法Hook——每次目标方法被调用时回调，无需声明Hooker类  
**参数**:
- `member`: 目标方法
- `callback`: `MethodHookCallback`（`beforeCall(CallFrame)` / `afterCall(CallFrame)`）
- `beforeCall` 可读写参数、返回 `false` 跳过原方法，或设置结果/异常；`afterCall` 可读取或改写结果
**返回**: `MethodCallHook` 实例，支持 `addHook(MethodHookCallback)` 与 `unHook()`

---

## 工具方法

### `addToVisit`
```java
public static boolean addToVisit(Class<?> clz);
```
**功能**: 注册类以便将来Hook

### `isMainThread`
```java
public static native boolean isMainThread();
```
**功能**: 检查当前线程是否为主应用线程

### `isHooked`
```java
public static native boolean isHooked(Class<?> clz);
```
**功能**: 验证类是否有活动的Hook

### `currentApplication`
```java
public static native Application currentApplication();
```
**功能**: 获取当前Application上下文

### `currentPackageName` / `currentProcessName` / `methodToString`
```java
public static native String currentPackageName();
public static native String currentProcessName();
public static native String methodToString(Member member);
```
**功能**: 获取当前包名/进程名，方法转字符串

### `currentInstrumentation` / `getMainHandler` / `getProfileFilePath` / `getThreadTid` / `getTid`
```java
public static Instrumentation currentInstrumentation();
public static Handler getMainHandler();
public static String getProfileFilePath();
public static native int getThreadTid(Thread thread);
public static native int getTid();
```
**功能**: 环境与线程信息（前三个经由内部 `ActivityThreadH` 镜像实现）

### `getCallerClass`
```java
public native static Class<?> getCallerClass();
```
**功能**: 获取调用者类

### `findClass`
```java
public static Class<?> findClass(String className);
public static Class<?> findClass(String[] className);
public static Class<?> findClass(String[] className, ClassLoader loader);
public static Class<?> findClassFromApplication(String className);
```
**功能**: 从所有类加载器中查找类

### `findMethod`
```java
public static native Method findMethod(Class<?> clz, Class<?>[] argTypes, int isStatic);
```
**功能**: 查找方法  
**参数**:
- `clz`: 目标类
- `argTypes`: 参数类型数组
- `isStatic`: 搜索标志（SEARCH_STATIC, SEARCH_INSTANCE, SEARCH_ALL）

### `getDeclaredMethods`
```java
public static native Method[] getDeclaredMethods(Class<?> clz, int isStatic);
```
**功能**: 获取声明的方法

### `searchMethodCaller` / `searchField` / `searchObject` 等搜索API
```java
public static int searchMethodCaller(Member method, SearchCallback<Member> callback, boolean pickFirst, int searchScope);
public static int searchMethodCaller(Class<?> clz, Member callee, SearchCallback<Member> callback, boolean pickFirst);
public static int searchMethodCallerFromClass(Member method, Class<?> clz, SearchCallback<Member> callback, boolean pickFirst);
public static int searchField(Field field, int operation, FieldCallback callback, boolean pickFirst, boolean searchPlatform);
public static int searchFieldClassRef(Field field, Class<?> clz, int operation, FieldCallback callback);
public static <T> int searchObject(Class<T> clz, SearchCallback<T> callback);
public static <T> List<T> searchObjects(Class<T> clz);
public static void searchBootClass(SearchClassCallback callback);
public static void searchApplicationClass(SearchClassCallback callback);
public static void searchClass(SearchClassCallback callback, int scope);
```
**功能**: 在堆/类加载器中搜索方法调用者、字段引用与对象实例

### `registerAlbNative` / `registerOceanTracker` / `drmSet`
```java
public static native boolean registerAlbNative(Class<?> AlbNative, Method m, Method enter, Method leave);
public static native boolean registerOceanTracker(Class<?> ocean);
public static synchronized native boolean drmSet(byte[] value);
```
**功能**: 注册native Hook回调（`AlbNative` 静态块自动调用）、ocean跟踪器、DRM设置

### `getRuntimeISA`
```java
public static native int getRuntimeISA();
```
**功能**: 获取运行时指令集架构  
**返回**: 当前CPU架构，如 `kArm`, `kArm64`, `kX86`, 或 `kX86_64`

### `getObjectAddress`
```java
public native static long getObjectAddress(Object object);
```
**功能**: 获取对象的内存地址

### `disableMethod`
```java
public static boolean disableMethod(Method method);
public static native boolean disableMethod(Method method, boolean throwException);
```
**功能**: 禁用方法

### `resetLogger`
```java
public static void resetLogger(Method infoLogger, Method errLogger);
```
**功能**: 重置日志器

### `disableLog`
```java
public synchronized static void disableLog();
```
**功能**: 禁用日志

---

## Native Hook (3.6.0+, extended in 4.0.0)

`qing.albatross.nativehook` 包提供了 native（C/C++）库Hook能力。4.0.0 新增延迟 Hook（`hookInstructionDelayed`/`hookNativeDelayed`）、`NativeCpuContext`、`@FuncHook`、CModule/NativeFunction 与 Stalker；见 [4.0.0 新增内容](#400-新增内容)。

### `AlbNative`
```java
public class AlbNative {
  public static void watchFunc(String symbol, long func);                                    // 监控函数调用
  public static void hookInit(String logPath);                                               // 初始化native hook日志
  public static boolean dumpNativeMethod(String outputPath);                                 // 导出native方法信息
  public static void registerLibraryCallback(SearchCallback callback, String libName);       // 注册库加载回调
  public static void enumerateModules(SearchCallback callback);                              // 枚举已加载的so库
  public static DlInfo openLib(String libName);                                              // 打开动态库（dlopen）
  public static HookRecord hookInstruction(String lib, String function, InstructionCallback onEnter,
                                           InstructionCallback onLeave, Object userdata);   // 指令级Hook
  public static HookRecord hookInstruction(long symbolAddress, InstructionCallback onEnter,
                                           InstructionCallback onLeave, Object userdata);
  public static int hookNative();                                                           // 按注解Hook native函数
  public static int hookNative(Class<?> hooker, String lib);
}
```
**功能**: native Hook入口。`hookNative` 会根据 `@TargetLibrary`（加载so）、`@Symbol`（解析符号地址）和 `@FuncBackup`（备份native函数）注解自动完成Hook。

### `DlInfo`
```java
public class DlInfo {
  public long enumerateFunctions(SearchCallback callback);   // 枚举库内函数
  public long getSymbolAddress(String symbol);               // 获取符号地址
  public void close();                                       // 关闭库句柄
  public void backup(long address, Method method);           // 备份native函数（占位）
}
```

### `Address`
```java
public class Address {
  public static Address malloc(int size, boolean clear);     // 分配内存
  public void clear();                                      // 清零
  public void delete();                                     // 释放（free）
  public long getAddress();
  public long getSize();
  public String readString(int maxLen);                     // 读取字符串
  public boolean writeString(String str);                   // 写入字符串
}
```

### `NativeInvokeContext`
native指令Hook回调中读写参数/返回值：
```java
public class NativeInvokeContext {
  public boolean isJavaThread();
  public long getNthArgument(int nth);
  public <T> T getNthArgument(int nth, Class<T> clazz);   // 读对象参数
  public void setNthArgument(int nth, long value);
  public void setResult(long value);
  public long getResult();
}
```

### `NativeMethodParser` / `NativeMethodRecord`
解析native方法签名（`ART`寄存器/参数类型），`NativeMethodRecord(byte[] args, byte retType)` 保存解析结果。32位机上`long`默认按单字处理，可用`@Word64`标记为64位。

### `Libc`
libc 常用函数（`open`、`read`、`write`、`close`、`malloc`、`free` 等）的封装，可直接调用。

### `SearchCallback` / `InstructionCallback` / `HookRecord`
- `SearchCallback`：`boolean match(String symbol, long addr, long size, int idx)` 搜索回调
- `InstructionCallback`：`void onCall(NativeInvokeContext ctx, Object userdata)` 指令回调
- `HookRecord`：`unHook()` 取消native指令Hook

---

## 4.1.0 新增内容

- **零 ClassLoader 装载（Route A）**
  - `static int Albatross.definePluginDex(String dexPath)`：把 dex 里的类按依赖拓扑序 define 进既有 loader。返回 `0` 成功、`1` 同内容已定义、`2` 内容变了须重启进程、`<0` 失败。
  - `static String[] Albatross.getDefinedDexClassNames(String dexPath)`：该 dex 已 define 的类名（点分），未登记返回 null。
  - `static void Albatross.unloadClasses(Collection<Class<?>>)`：按类卸钩（零 loader 下不能按 loader 卸）；卸钩成功会清 native CLASS_HOOK 标志，插件 reload 可复用同一 Class。
  - `static String Albatross.classLoaderCensus()`：每行 `tag|class|identityHash|toString`，用于确认没有 `InMemoryDexClassLoader`、agent 与 app 不是同一个 loader 实例。
- **内联防护**
  - `static void Albatross.runWithAsyncInlinePrevent(Runnable)`：在当前线程强制走异步调用方发现（返回后恢复）；用于插件生命周期回调等"装钩必须快"的路径。
  - 调用方发现增加去重：同一 callee 在一次发现里只展开一次（菱形/环不再指数展开）。
- **动态 Hook**：`hookMethod` 并发安全；句柄被并发卸载时条件摘除死条目并重装，`IllegalStateException` 不再逃逸（返回活句柄或 null）。
- **身份投影**
  - `static void Albatross.setCurrentProcessNameOverride(String)`：投影 `Process.myProcessName()`（API 33+）与 `ActivityThread.currentProcessName()`；null/空 = 回退宿主。
  - `setCurrentApplicationOverride` / `setCurrentPackageNameOverride` / `clearIdentityOverride`：三路 override 一起清。
  - `static String peekProcessNameOverride()` / `static Application peekApplicationOverride()`：host 单测读取（生产代码不要用）。
- **命名空间派生**：`frameworkPackage()`、`frameworkPrefix()`、`corePrefix()`（按 `Albatross` 运行时类名反推，改名构建下用于栈帧过滤/白名单）。
- **Native/Stalker**：`AlbNative.stalkerConfigureWindow(timeoutMs, maxEvents)`；`Stalker.tryFollowThread` 先写窗口配置后校验 tid（失败不复活已停窗口）。
- **RPC 契约**：客户端非 `@Broadcast` RPC 方法、服务端 `@Broadcast` 实现都必须声明 `native`（否则 `registerApi`/`registerMethod` 抛异常）。
- **注解**：`@FuncReplace` / `@FuncBeforeCall` / `@FuncAfterCall`、`@TargetLibrary.pendingHook`、`CallWay.NO_JIT`；`@StaticMethodBackup.targetExec` 默认 `DO_NOTHING`；`@ArgumentType`/`@ArgumentTypeName` 的 `className`/`targetClass` 生效。

## 4.0.0 新增内容

本文档覆盖核心 API。4.0.0 新增：

- **动态 Java 方法 Hook**：`Albatross.hookMethod(Member, MethodHookCallback)`，`CallFrame` 提供 before/after 回调；`MethodCallHook` 支持 `addHook`/`unHook`。
- **CModule / NativeFunction**：`CModule.compile(...)`、`getAddress`/`hasSymbol`/`getFunction`/`close`；`NativeFunction(address, retType, argTypes...).call(...)`；`alb_module_init`/`alb_module_fini` 生命周期；编译缓存；`CModuleCompileException`。
- **Stalker**：`followFunction`/`followSymbol`/`followCurrentThread`、CALL/RET/EXEC/BLOCK/COMPILE 事件、`StalkerConfig`、`StalkerIterator`/`StalkerTransformer`/`StalkerCallout`、include/exclude、超时/事件上限/停止原因。`followThread` 仍为实验性，arm32 不支持 `putCallout`。
- **Ocean tracer**：`OceanTracker`/`OceanSinker`/`EventType`、`KeyWordSinker`/`StringSinker`/`DefaultSinker`、`OceanLogger`、trace 窗口与包白名单。
- **异步 RPC**：`@AsyncRpc`（`qing.albatross.server`）与异步 `registerMethod`，用于耗时 RPC。
- **延迟 native Hook**：`AlbNative.hookInstructionDelayed`/`hookNativeDelayed`、`DelayedHookRecord`、`NativeCpuContext`、`@FuncHook`。
- **稳定性**：16KB 页对齐、`HookRecord.hookWay` 布局同步、x86 32 位 release 的 `Thread::DecodeObject` 内联汇编修复。

完整用法见 [api_documentation.md](../api_documentation.md)。

## 使用示例

### 示例1: 基本Hook
```java
@TargetClass(Activity.class)
public class ActivityHooker {
    @MethodHookBackup
    private void onCreate(Bundle savedInstanceState) {
        Log.d("Albatross", "Activity created!");
        onCreate(savedInstanceState);
    }
}

// 应用Hook
Albatross.hookClass(ActivityHooker.class);
```

### 示例2: 指令Hook
```java
Method targetMethod = MyClass.class.getDeclaredMethod("targetMethod");
boolean ok = Albatross.hookInstruction(targetMethod, 0, 10, new InstructionListener() {
    @Override
    public void onEnter(Member method, Object self, int dexPc, InvocationContext invocationContext) {
        Log.d("Albatross", "Instruction at dexPc: " + dexPc);
    }
});
```

### 示例3: 事务Hook
```java
Albatross.transactionBegin();
Albatross.setExecConfiguration(
    ExecutionOption.JIT_OPTIMIZED,
    ExecutionOption.JIT_OPTIMIZED
);
Albatross.hookClass(MyHooker.class);
Albatross.transactionEnd(true);
```

### 示例4: 字段访问
```java
@TargetClass(className = "com.example.TargetClass")
public class TargetHooker {
    @FieldRef
    static int mSecretField;

    public static void readSecretField(Object target) {
        if (Albatross.isFieldEnable()) {
            // 通过convert访问字段
            TargetHooker hooker = Albatross.convert(target, TargetHooker.class);
            int value = hooker.mSecretField;
            Log.d("Albatross", "Secret value: " + value);
        }
    }
}
```

### 示例5: Native Hook（3.6.0+，4.0.0 扩展）
```java
// 打开动态库并查找符号
DlInfo lib = AlbNative.openLib("libc.so");
if (lib != null) {
    long mallocAddr = lib.getSymbolAddress("malloc");
    Log.d("Albatross", "malloc address: 0x" + Long.toHexString(mallocAddr));
    lib.close();
}

// 按注解Hook native函数
@TargetLibrary("log")
class LiblogH {
    @Symbol("__android_log_print")
    static long logPrintAddr;

    @FuncBackup("__android_log_print")
    private static native int logPrintBackup(int prio, String tag, String msg);

    @FuncHook("__android_log_print")
    static int logPrint(int prio, String tag, String msg) {
        return logPrintBackup(prio, tag, "hooked: " + msg);
    }
}
AlbNative.hookNative(LiblogH.class, "log");
```

---

## 重要说明

1. **版本要求**:
   - 最低支持 Android 8.0（API 26），API < 26 运行期主动拒载；字段备份在 Android 8.0+ 默认启用

2. **编译策略**:
   - 调试模式: 无优化,保持原有的执行方式
   - 发布模式: JIT/AOT,机器码执行

3. **架构支持**:
   - x86, x86_64, ARMv7, ARM64

4. **错误处理**:
   - 始终将Hook操作包装在try-catch中
   - 检查返回值以确认成功状态

5. **事务使用**:
   - 始终配对使用 `transactionBegin/End` 调用
   - 事务失败时会自动回滚

6. **性能优化**:
   - 使用事务进行批量Hook操作
   - 合理设置编译选项
---

本API文档提供了使用Albatross构建高级Hook场景的基础。要获得完整功能，请结合[注解参考文档](annotatin_reference_CN.md)中描述的注解系统使用这些方法。
