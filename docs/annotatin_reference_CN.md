# Albatross 注解参考

Albatross是一个基于注解驱动的Android Hook和反射框架，旨在运行时动态修改类和方法的行为。它通过Java注解提供声明式Hook方法，允许开发者定义**Hooker**——表示被Hook目标类的镜像类。Albatross支持多种执行策略，包括**JIT（即时编译）**、**AOT（预编译）**和**解释模式**，可通过配置选项进行控制。

---

## 核心概念

### 1. Hooker
**Hooker**是一个镜像目标类并包含Hook或备份其方法和字段逻辑的类。它作为代理来拦截和修改原始类的行为。

#### Hooker的职责：
- 通过`@MethodHook`、`@StaticMethodHook`或`@ConstructorHook`定义目标方法的替换逻辑
- 通过`@MethodBackup`、`@StaticMethodBackup`或`@ConstructorBackup`定义原始行为的备份逻辑
- 使用`@FieldRef`访问和操作目标类的字段
- **执行配置**控制代码如何编译和执行（JIT/AOT/解释模式）

### 2. TargetClass
**目标类**是被Hook的类。它通过在Hooker类上使用`@TargetClass`注解定义，或手动传递给`hookClass(hooker, targetClass)`方法。

#### `@TargetClass`属性：
| 属性        | 类型            | 描述 |
|-------------|-----------------|------|
| `value()`        | `Class<?>`      | 目标类类型 |
| `className()`    | `String[]`      | 要匹配的类名数组（用于不可访问或延迟加载的类） |
| `pendingHook()`  | `boolean`       | 如果为true，Hook将延迟到类加载时执行 |
| `hookerExec()`   | `int`           | Hooker本身的执行策略 |
| `targetExec()`   | `int`           | 目标类的执行策略 |
| `targetClassExec()` | `int`        | 目标类的其他（未Hook）方法是否编译 |
| `hookerBackupExec()` | `int`      | Hooker备份方法的执行策略 |
| `image()`        | `boolean`       | 是否为镜像类（默认true） |
| `required()`     | `boolean`       | 如果为true，找不到类时抛出错误 |

---

## Hook和备份注解

Albatross提供了丰富的注解来定义方法和构造函数的Hook和备份逻辑。

### 方法Hook
| 注解              | 描述 |
|-------------------|------|
| `@MethodHook`           | 替换目标方法 |
| `@MethodBackup`         | 备份原始方法 |
| `@MethodHookBackup`     | `@MethodHook`和`@MethodBackup`的组合 |
| `@StaticMethodHook`     | 替换静态方法 |
| `@StaticMethodBackup`   | 备份静态方法 |
| `@StaticMethodHookBackup` | `@StaticMethodHook`和`@StaticMethodBackup`的组合 |
| `@ConstructorHook`      | 替换构造函数 |
| `@ConstructorBackup`    | 备份构造函数 |
| `@ConstructorHookBackup`| `@ConstructorHook`和`@ConstructorBackup`的组合 |

免签名的动态 Hook 使用 `Albatross.hookMethod(Member, MethodHookCallback)`，回调为 `MethodHookCallback`（`beforeCall`/`afterCall(CallFrame)`）。框架内部用 `DynMethodStubs`/`DynStaticMethodStubs` 生成 stub；声明式镜像类 Hook 使用 `@MethodHook`。

### 通用注解属性：
| 属性        | 类型            | 描述                                            |
|-------------|-----------------|------------------------------------------------|
| `name()`         | `String[]`      | 要Hook的方法名称                           |
| `value()`        | `String[]`      | 参数类名                                   |
| `isStatic()`     | `boolean`       | 指示方法是否为静态                      |
| `targetClass()`  | `Class<?>`      | 显式指定目标类                    |
| `className()`    | `String[]`      | 延迟或不可访问类的类名       |
| `required()`     | `boolean`       | 如果为true，找不到方法时抛出错误 |
| `hookerExec()`   | `int`           | Hook方法的执行策略               |
| `targetExec()`   | `int`           | 原始方法的执行策略（`@MethodHook`/`@StaticMethodHook`/`@ConstructorHook`没有此属性） |
| `option()`       | `byte`          | Hook行为选项（如`DefOption.VIRTUAL`）    |
| `triggerFieldName()` | `String`    | 触发Hook的字段名，更精确地控制Hook时机 |
| `minAppVersion()`, `maxAppVersion()`, `appVersion()` | `int` | 生效的应用版本约束        |
| `minSdk()`, `maxSdk()` | `byte`     | Hook的SDK版本约束                    |
| `callWay()`      | `int`           | 备份方法调用原始方法的方式（`CallWay.ORIGIN`/`CURRENT`/`MIRROR`） |

---

## 字段访问

使用`@FieldRef`从Hooker访问目标类的字段。

### `@FieldRef`属性：
| 属性        | 类型            | 描述                                           |
|-------------|-----------------|------------------------------------------------|
| `value()`        | `String[]`      | 要访问的字段名称                         |
| `targetClass()`  | `Class<?>`      | 显式指定目标类                   |
| `className()`    | `String[]`      | 延迟或不可访问类的类名      |
| `required()`     | `boolean`       | 如果为true，找不到字段时抛出错误 |
| `option()`       | `int`           | 解析选项（如`DefOption.VIRTUAL`）  |

**写目标字段（包括 `final` 字段）。** `hookClass()` 之后 Hooker 字段就是目标字段的别名，读写直达目标的
实例/静态存储。目标 `final` 字段可以写：绑定时框架只清掉 **Hooker 字段** 的 `ACC_FINAL`（目标类不受
影响），所以在任何类里写都能成功，各 Android 版本一致。**不要用源码直读目标字段来做写后自检**——
javac 会把「`final` + 常量表达式」的字段当编译期常量内联（实例 `final` 也一样），读到的可能是旧值而
写入其实已经落地；回读请用 Hooker 字段、`java.lang.reflect.Field.get` 或 `FieldDef`。embedded + AOT
形态下读写请一律改用 `FieldDef`（运行期改写的偏移对 AOT 编译过的代码不可见）。

---

## 执行选项（`ExecutionOption`）
Albatross允许使用位标志对Hooker和目标代码在运行时的执行方式进行细粒度控制。

### 支持的编译选项
| 标志                     | 描述                    |
|--------------------------|------------------------|
| `DO_NOTHING`           | 不编译                 |
| `DEFAULT_OPTION`        | 使用默认执行策略 |
| `JIT_OSR`            | 栈上替换（OSR）     |
| `JIT_BASELINE`       | 基线编译           |
| `JIT_OPTIMIZED`      | 优化编译          |
| `DECOMPILE`          | 反编译（与`INTERPRETER`同值） |
| `INTERPRETER`      | 使用解释器模式               |
| `DISABLE_AOT`          | 禁用AOT代码               |
| `DISABLE_JIT`          | 禁用JIT编译        |
| `AOT`                  | 使用AOT                        |
| `NATIVE_CODE`          | 原生机器码（AOT+JIT优化，默认） |

### 常见组合：
| 组合               | 描述               |
|-------------------|-------------------|
| `RECOMPILE_OSR`         | JIT重新编译 + OSR       |
| `RECOMPILE_BASELINE`    | JIT重新编译 + 基线  |
| `RECOMPILE_OPTIMIZED`   | JIT重新编译 + 优化 |

---

## 定义选项（`DefOption`）

控制Albatross如何在目标类中解析方法和字段。

| 选项        | 描述 |
|-------------|------|
| `DEFAULT`     | 使用默认解析策略 |
| `NOTHING`     | 不Hook或备份 |
| `VIRTUAL`     | 如需要从父类解析 |
| `INSTANCE`    | 使用实例确定字段类型 |

---

## 参数匹配

Albatross通过注解支持高级参数匹配：

### `@ParamInfo`
用于在类型推断不可能时显式指定参数的类名。

```java
void someMethod(@ParamInfo("com.example.MyClass") Object obj);
```

### `@FuzzyMatch`
标记参数（或方法返回值）进行模糊匹配：基元类型与其包装类可互换，子类匹配也被接受。

```java
void someMethod(@FuzzyMatch int count);
```

### `@ArgumentType`、`@ArgumentTypeName`、`@ArgumentTypeSlot`
用在`@FieldRef`字段上，声明集合字段的泛型参数类型，以便解析出精确的元素类：
- `@ArgumentType` — 通过`Class<?>[] value()`、`className()`、`targetClass()`、`exactSearch()`指定
- `@ArgumentTypeName` — 通过类名字符串（`value()`、`className()`、`targetClass()`）指定
- `@ArgumentTypeSlot` — 命名一个参数槽位（`value()`），Hook后由Hook/备份方法的参数名填充

```java
@TargetClass(className = "com.example.SomeService")
static class ServiceH {
  @FieldRef
  @ArgumentType(List.class)
  List<Object> mList;
}
```

---

## Native Hook 注解（3.6.0+，4.0.0 扩展）

Albatross 3.6.0 新增了由 `qing.albatross.nativehook.AlbNative` 驱动的 native（C/C++）库Hook支持。4.0.0 新增 `@FuncHook`、延迟 Hook（`hookNativeDelayed`）、CModule/NativeFunction 与 Stalker。以下注解用于声明 native Hook 目标：

### `@TargetLibrary`
放在Hooker类上，声明要加载的native库（`.so`）。值为库名，**不含** `lib` 前缀和 `.so` 后缀。

```java
@TargetLibrary("log")
public class LiblogH {
  // ...
}
```

### `@Symbol`
放在`long`字段上，声明一个native符号。`AlbNative.hookNative()`运行时，字段会被填充为通过`dlsym`解析出的符号地址。

```java
@TargetLibrary("log")
public class LiblogH {
  @Symbol("__android_log_print")
  static long logPrintAddr;
}
```

### `@FuncBackup`
放在native方法上，备份一个native函数。值为要备份的符号名。

```java
@TargetLibrary("log")
public class LiblogH {
  @FuncBackup("__android_log_print")
  private static native int logPrint(int prio, String tag, String msg);
}
```

### `@FuncHook`
放在替换 native 函数的 Java 方法上；对应的 `@FuncBackup` native 方法提供原函数，`AlbNative.hookNative` 与 `AlbNative.hookNativeDelayed` 负责安装替换。当 Java 方法名与 native 符号名不同时，用 `value()` 指定符号（如 `@FuncHook("__android_log_print")`）。

```java
@TargetLibrary("api")
class ApiHooker {
  @FuncBackup
  static native int getInt$Backup(int v);

  @FuncHook
  static int getInt(int v) {
    return getInt$Backup(v + 1);
  }
}
```

### `@FuncReplace` / `@FuncBeforeCall` / `@FuncAfterCall`（4.1.0）

三个注解用于声明 native 回调槽（`AlbNative.hookNative` 识别；当前版本只识别注解并记录
`not implemented yet`，尚未启用回调语义）：

- `@FuncReplace`：整体替换目标函数。
- `@FuncBeforeCall`：目标函数执行前回调，随后继续执行原函数。
- `@FuncAfterCall`：目标函数返回后回调，可读取/覆盖返回值。

```java
@TargetLibrary("api")
class ApiSlots {
  @FuncReplace
  static int getInt(int v) { ... }

  @FuncBeforeCall("native_init")
  static void beforeInit() { ... }
}
```

### `@TargetLibrary(pendingHook = true)`（4.1.0）
`pendingHook` 打开后允许在目标库尚未加载时先登记 Hook，库加载完成后再安装。

### `@Word64`
在32位平台上，`long`参数/返回值默认按单字处理。用`@Word64`标记参数或方法，强制按64位处理。

```java
@Word64
private static native long readCounter(int base);
```

---

## 辅助注解

- **`@Alias`** — `@Target(FIELD, METHOD)`，`String value()`。给方法/字段起别名，混淆后仍能找到目标。
- **`@ByName`** — `@Target(FIELD, METHOD)`，`String value()`，`boolean onlyAnno()`。按名字匹配目标成员。
- **`@ExecutionMode`** — `@Target(METHOD)`，`int value()`（默认`NATIVE_CODE`）。设置单个方法的执行模式。
- **`@CallWay`** — 常量类：`ORIGIN=0`、`CURRENT=1`、`MIRROR=2`、`NO_JIT=4`（禁用 JIT 编译的调用方式）。定义备份方法如何调用原始方法。
- **`@AsyncRpc`** — `qing.albatross.server.AsyncRpc`，`@Target(METHOD)`。标记 RPC 方法异步执行：agent 将其交给工作线程，耗时/阻塞调用不会占用 epoll 循环。

---

## 错误处理和必需标志

- **AlbatrossErr**: 表示Hooker类中的结构或关键错误。
- **RequiredErr**: 如果找不到必需字段/方法/类且`required=true`时抛出。

### 错误处理策略：
- 如果`required = true`且元素缺失 → 抛出异常并中止Hook
- 如果`required = false`且元素缺失 → 记录警告并继续

---

## 快速开始

### 步骤1：定义Hooker类

```java
@TargetClass(Activity.class)
public class ActivityH {

  // 由ActivityH自动激活
  @TargetClass(Bundle.class)
  public static class BundleH {
    @FieldRef
    public static Bundle EMPTY;

  }

  @FieldRef
  public boolean mCalled;


  @MethodBackup(option = DefOption.VIRTUAL)
  private native boolean isFinishing();

  public static boolean finish(ActivityH h) {
    return h.isFinishing();
  }

  @MethodHookBackup
  private void onCreate(BundleH savedInstanceState) {
    assert BundleH.EMPTY == Bundle.EMPTY;
    assert !mCalled;
    onCreate(savedInstanceState);
    assert mCalled;
  }
}

```

### 步骤2：应用Hook逻辑

```java
try {
    Albatross.hookClass(ActivityH.class);
} catch (AlbatrossErr e) {
    Log.e("Albatross", "Hook failed: " + e.getMessage());
}
```

---

## 高级用法

### 延迟Hook
```java
@TargetClass(className = "com.example.LazyClass", pendingHook = true)
public class LazyClassHooker {
    @MethodHook
    private void someMethod() {
        // Hook逻辑
    }
}
```

### 字段访问示例
```java
@TargetClass(className = "com.example.TargetClass")
public class TargetHooker {
    @FieldRef(required = true)
    public String mSecretField;
    
    @FieldRef(option = DefOption.VIRTUAL)
    public static int sStaticField;
    
    public static void accessFields(Object target) {
        TargetHooker hooker = Albatross.convert(target, TargetHooker.class);
        String secret = hooker.mSecretField;
        int staticValue = TargetHooker.sStaticField;
    }
}
```

### 构造函数Hook
```java
@TargetClass(className = "com.example.TargetClass")
public class ConstructorHooker {
    @ConstructorHook
    private void init(String param) {
        Log.d("Albatross", "Constructor called with: " + param);
        init(param); // 调用原始构造函数
    }
}
```

### 静态方法Hook
```java
@TargetClass(className = "com.example.Utils")
public class UtilsHooker {
    @StaticMethodHook
    private static String processData(String input) {
        Log.d("Albatross", "Processing: " + input);
        return processData(input); // 调用原始方法
    }
}
```

---

## 最佳实践

1. **使用事务进行批量Hook**：
   ```java
   Albatross.transactionBegin();
   Albatross.hookClass(Hooker1.class);
   Albatross.hookClass(Hooker2.class);
   Albatross.transactionEnd(true);
   ```

2. **合理设置执行选项**：
   ```java
   @TargetClass(targetExec = ExecutionOption.JIT_OPTIMIZED, 
                hookerExec = ExecutionOption.INTERPRETER)
   public class OptimizedHooker {
       // Hooker实现
   }
   ```

3. **使用required标志控制错误处理**：
   ```java
   @FieldRef(required = false)  // 可选字段
   public String optionalField;
   
   @MethodHook(required = true)  // 必需方法
   private void criticalMethod() {}
   ```

4. **利用参数类型推断**：
   ```java
   @MethodHook
   private void methodWithComplexParams(@ParamInfo("com.example.ComplexType") Object param) {
       // 复杂参数类型的Hook
   }
   ```

---

本注解参考文档提供了使用Albatross注解系统构建强大Hook场景的完整指南。结合[API文档](api_documentation_CN.md)使用这些注解可以实现复杂的运行时行为修改。
