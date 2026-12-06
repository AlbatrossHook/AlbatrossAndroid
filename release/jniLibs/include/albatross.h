//
// Created by QingWan on 24-5-15.
//

#ifndef ALBATROSS_HOOK_ALBATROSS_H
#define ALBATROSS_HOOK_ALBATROSS_H

//#include "base_types.h"

#ifdef __cplusplus
extern "C" {
#define API extern "C"  [[maybe_unused]] __attribute__((visibility("default")))
#else
#define API __attribute__((visibility("default")))
#endif
#define ALBATROSS_VERSION 7

API int AlbatrossGetVersion();

API void *AlbDlsym(void *handle, const char *name);

/*
 * 按模块名解析符号，**包含 LOCAL/HIDDEN**（只在 .symtab 里、不在 .dynsym 的
 * 符号）。典型目标：arm64 bionic libc 的 `__openat` —— libc.map.txt 把它标成
 * `# arm x86`，arm64 上不在 .dynsym，libc 的 dlsym 拿不到；而 open/openat/
 * fopen/__open_2/opendir 最终都 `bl __openat`，是 io 拦截唯一的 choke point。
 *
 * module 与 AlbDlopen 的 libpath 同口径：/proc/self/maps 路径里的子串
 * （"libc.so"、完整路径、in-apk 库名都可以）。解析路径复用 AlbDlopen +
 * ELF reader：动态符号表 → 文件 .symtab → .gnu_debugdata → 已加载镜像 dynsym。
 *
 * 成功返回 ALB_SYM_OK 并把地址写入 *out；失败返回下面的明确负码，*out 置
 * NULL。**不要**用"返回 0"表示找不到：模块被 strip（NO_SYMTAB）与符号不存在
 * （NOT_FOUND）是两种处置（前者应走 degraded 路径，后者多半是名字/版本问题）。
 * 需求与验收见 doc/framework_feedback/req-native-local-symbol-20261022.md
 */
enum {
  ALB_SYM_OK = 0,
  /* module/name/out 为空，或 module/name 是空串 */
  ALB_SYM_ERR_ARG = -1,
  /* 模块没加载 / 映像文件打不开（AlbDlopen 失败） */
  ALB_SYM_ERR_MODULE = -2,
  /* 模块有静态符号表，但没有这个符号 */
  ALB_SYM_ERR_NOT_FOUND = -3,
  /* 模块没有 .symtab/.gnu_debugdata（被 strip），dynsym 里也没有 */
  ALB_SYM_ERR_NO_SYMTAB = -4,
};

API int AlbResolveModuleSymbol(const char *module, const char *name, void **out);

API void *AlbDlopen(int pid, const char *libpath, int flags);

API void *AlbDlopenSelf(const char *libpath, int flags);

/* 模块基址(vaddr 0 的运行时地址), 配合符号地址可换算偏移: offset = symbol - base。
 * handle 来自 AlbDlopen/AlbDlopenSelf。 */
API void *AlbGetModuleBase(void *handle);

/*
 * 注册"期望基址": 同一文件被加载多份时(典型是 libart —— 我们 dlopen 一份、
 * ART 初始化时在 classloader namespace 又加载一份), AlbDlopen/AlbDlsym 按名字
 * 扫 maps 只能挑到其中一份, 而符号地址与静态数据是每份独立的, 挑错会得到
 * "JNI_GetCreatedJavaVMs 返回 0 个 VM"这类难查的失败。
 * 用 dladdr(正在使用的函数地址) 取出自己那份的基址(dli_fbase)注册后, 同名其它
 * 实例一律跳过; 传 NULL 取消注册。
 */
API void AlbSetPreferredModuleBase(const char *libpath, void *base);

API int AlbDlclose(void *handle);


/* 回调第 4 参是"该次映射的文件偏移"(多数平台为 0), 不是模块大小——
 * 要模块区间请自解析 /proc/pid/maps。坑见
 * doc/pitfalls/pitfall-enumerate-modules-param-20261005.md */
typedef int(*search_func)(void *data, const char *name, void *addr, unsigned long file_offset);

API void *AlbIterSymbol(void *handle, search_func func, void *data);


API void AlbEnumerateModules(int pid, search_func callback, void *data);

typedef struct InvocationContext InvocationContext;

typedef void (*enter_listener)(InvocationContext *invocationContext, void *data);

typedef void (*leave_listener)(InvocationContext *invocationContext, void *data);

typedef void (*DetachCallback)(void *func, void *user_data);

/* 事务 API（C 面）：Begin/End 必须**同一线程**成对调用 —— 事务层数与待排空的
 * 任务队列都在 Interceptor 单例里，是**全局**状态（不是每线程 depth），返回值
 * 即剩余全局事务层数；变更锁同线程可重入，非持有者释放无效。
 * 在没有 Begin 的线程上调 End 属误用：它会减全局层数，全局归零时还会在**错误
 * 线程**上排空别的线程排队的装/卸钩任务；而原线程持有的变更锁不会因此释放
 * （后续 Begin 阻塞，或触发 TransactionMonitor 的断言 abort）。
 * 同线程嵌套或用 try/finally 保证配对（把 Begin/End 拆到不同线程等于在错误线程
 * 提交）。AlbatrossTransactionForceEnd 是异常路径逃生口：把本线程未配对的事务
 * 压平（待生效的装/卸钩立即提交）并释放本线程持有的变更锁，不影响别的线程。
 * 注意与 Java 区分：`Albatross.transactionBegin/transactionEnd` 才是每线程
 * depth/queue（transaction_tasks.*），跨线程 End 不排空原线程队列；见
 * doc/architecture/inject-and-rpc.md。
 */
API int AlbatrossTransactionBegin();

API int AlbatrossTransactionEnd();

API void AlbatrossTransactionForceEnd();

/*
 * W^X 模式开关（默认关闭）：给"禁 RWX 的 seccomp 目标"用 —— minijail 白名单
 * 可以只放行 RW 与 RX、拒绝 W|X 组合的 mprotect/mmap（如 qcrilNrd 的
 * /vendor/etc/seccomp_policy/qcrilnr@2.0.policy），此时把代码页翻 RWX 会被
 * 策略 SIGSYS 直接杀掉进程（libminijail log_sigsys_handler）。打开后：
 *  - 目标入口只写单字(4B)补丁，经免翻转后端（/proc/self/mem 的 pwrite，
 *    内核 FOLL_FORCE）写回，全程不发 mprotect；
 *  - 跳板批次只复用未提交(RW)页，不复用已提交(RX)批次；
 *  - memfd 批次自动退回匿名批次（memfd 的 RX 视图写不进，且策略通常没有
 *    memfd_create）。
 * 该模式的开关必须显式声明：不要用"试一次 mprotect(RWX)"探测能力
 * （minijail 的动作是 SIGSYS，一探即死）。返回 0 成功。
 * 机制与实测见 doc/framework_feedback/req-wxorx-seccomp-no-rwx-20261009.md
 */
API int AlbatrossSetWxorxMode(int enable);

/*
 * arm64 near stub 预留页（默认模式与 W^X 共用；其它架构 no-op 返回 0）。
 *
 * 入口补丁恒为单条 4B B（±128MB），跳板/近处 stub 必须落在目标 ±128MB 内。
 * 长进程（建过 JVM、跑过几十个钩子）里 libc/libart 周边常常连 4KB 空洞都不剩，
 * 16KB 近切片与 4KB near stub 页全部失败 ⇒ 装钩失败。本 API 在**任何装钩之前**
 * 按 anchor（libc、libart）各预留一页 near stub 槽（4KB、128 槽），后续装钩
 * 直接复用，不再依赖当时的地址空间碎片。
 *
 * - 幂等：该模式下已有可达页时不重复占页（get_interceptor() 首次创建、
 *   AlbatrossSetWxorxMode() 与注入链 inject_entry() 都会调用它）。
 * - 返回值：已就绪的 anchor 数（0..2）；解析不到 anchor（宿主/非 Android）
 *   或预留失败时为 0 或部分值，不阻塞装钩（真正装不上时
 *   AlbatrossNearStubFailCount 会计数并打日志）。
 */
API int AlbatrossReserveNearStubPages();

/*
 * 释放 near stub 预留页（进程收尾/卸载用）。只释放**没有在役槽**（入口 B 可能
 * 指向的借出槽）的页；仍有借出槽的页保留。返回释放的页数。
 * 注意 AlbatrossDestroy() **不**释放它们（进程级资源，跨实例复用；按 entry
 * 记账的 mmap 检查会把"删实例释放早于基线的页"记成负泄漏）——要回收请显式
 * 调用本 API。
 */
API int AlbatrossReleaseNearStubPages();

/*
 * 因"近空间不足"（±128MB 内既拿不到近切片也拿不到 near stub 槽/页）导致装钩
 * 失败的累计次数（其它架构恒 0）。首次与每 64 次各打一行诊断日志：装钩失败
 * 不允许静默（上层会把"装不上"当成"符号不存在"）。矩阵/插件可据此区分
 * "地址空间碎片导致的失败"与符号/策略问题。
 */
API unsigned int AlbatrossNearStubFailCount();

/*
 * 替换式装钩（改目标函数入口，replacement 全权接管；origin_func 收备份跳板）。
 *
 * 返回 0 = 装钩成功（此后 replacement 生效、*origin_func 可调用）；非 0 =
 * 干净失败，目标入口一个字节都没动。**成功之后不会再有"延迟崩"**：入口补丁的
 * 落点必须在装钩时就可达——arm32 的入口窗口按"可重定位序言长度"缩到 4/6 字节
 * 时只能写相对分支（Thumb B.W ±16MB），而 replacement 在框架 so 里、与目标常
 * 相距数百 MB，这种情况改走就近 stub（绝对远跳）；近空间也拿不到就返回失败，
 * 绝不写一条到不了的入口分支（历史形态：返回 0、第一次调用即 SIGSEGV/SIGBUS）。
 * 坑见 doc/pitfalls/pitfall-arm32-short-redirect-far-replacement-20261111.md
 */
API int AlbatrossHookFunc(void *address, void *replace_func, void **origin_func);

API void *AlbatrossGetBackup(void *address);

API int AlbatrossUnHook(void *address);

typedef enum {
  INSTRUMENT_NOTHING = 0,
  INSTRUMENT_NO_GUARD = 0x1,
  INSTRUMENT_IGNORE_GUARD = 0x2,
} InstrumentFlags;

/* 目标函数是否走"间接返回"约定（arm64 = 入口处先读 x8，sret 缓冲指针；HIDL 的
 * Return<void>、>16 字节的结构体返回都是这一形态）。返回 1/0，-1 = 判不了（本架构
 * 不做判定，或地址读不出可重定位的入口）。没装过钩也能查：只读分析，不写任何内存。
 *
 * 用途：替换式（AlbatrossHookFunc）装这种目标时，replacement **必须**按同样的返回
 * 约定声明（arm64 上声明成 >16 字节的结构体/非平凡类型，让编译器把调用方的 sret 缓冲
 * 原样转给 backup 调用）；声明成 void/标量会让原函数经 backup 拿到垃圾 x8，目标在写
 * 自己的返回值时崩。框架在装替换式钩子时会对这种目标告警一次；想先查再决定就用这个。
 * 纯观测请用 AlbatrossHookInstrument（派发层对寄存器是 ABI 透明的）。
 * 坑见 doc/pitfalls/pitfall-scratch-reg-clobbers-sret-20261010.md */
API int AlbatrossTargetUsesIndirectReturn(void *address);

/* 返回值 = listener id(>= 1) 或负错误码；**id 从 1 起编号，0 不是合法 id**。
 * 用 "id > 0" 判装钩成功、把该 id 交给 AlbatrossUnHookInstrument 卸载；id 为负 = 装钩失败。
 *
 * **不需要 leave 就把 on_leave 传 NULL**（只观测 enter 时这是零代价路径：不注册 leave
 * 监听器 ⇒ 派发层不种"改写入参返回地址"的陷阱）。**别传"空实现"充数**——空实现同样会计入
 * on_leave_listener_num、照样把陷阱装上。
 *
 * **on_leave 只对"函数入口站点"生效**：leave 派发靠改写进入目标时保存的返回地址实现，
 * 挂钩点落在函数中段（典型的"符号基址 + 偏移"观测点）时，被钩代码在到达挂钩点之前就
 * 把真返回地址存进了自己的帧，返回不走被改写的那份 ⇒ leave 永远到不了（且该条目在
 * 修复前的版本上只增不减、会与入口站点的 leave 错账崩）。arm64 装钩期会按站点形态判定
 * （前一条指令 / 站点首指令，见 src/interceptor/site_shape.h）并把这类站点自动降级为
 * enter-only：**条目不泄漏、on_leave 不触发**（装钩时 AlbLog 告警一次）。
 * 中段点观测请只注册 on_enter（on_leave 传 NULL）。机制与实测见
 * doc/pitfalls/pitfall-instrument-midfunc-leave-20261014.md */
API long AlbatrossHookInstrument(void *address, enter_listener on_enter, leave_listener on_leave,
    DetachCallback on_detach, void *user_data, int instrumentFlags);

/* listenerId >= 1 = 只卸该监听器；< 0 = 卸该地址上的全部监听器。 */
API int AlbatrossUnHookInstrument(void *address, long listenerId);

/*
 * 尾跳替换（tail replace）+ 入口监听器。
 *
 * 语义：进入 address 时先按注册顺序调用 on_enter（user_data 原样透传）；监听器返回后
 * 用**调用方进来时的寄存器与栈**直接跳到 replace_func —— 不种 leave 陷阱、不留下任何
 * 框架帧，replace_func 必须自己按原调用约定返回给 address 的调用方。
 *
 * 用途：给"把目标入口接回 ART 过渡帧"的场景用 —— 例如让被替换的 Java native 方法
 * 尾跳到 art_quick_generic_jni_trampoline，由 ART 为**这个方法本身**建 JNI 过渡帧、
 * 把线程转成 kNative，再进入 JNI 入口：阻塞 I/O 期间 GC 不再等它，栈遍历也有正确的
 * 过渡帧可停（等价于动态 hook 的桥方法布局，见 src/android/dynamic_hook.cpp 的
 * dyn_emit_trampoline 注释）。普通替换式钩子（AlbatrossHookFunc）会把返回地址改成框架
 * 的 leave 跳板，那种帧不能出现在 ART 过渡帧的调用者链上。
 *
 * 监听器里可以用 AlbatrossSetReturnResult 短路：这时不跳 replace_func，直接带返回值
 * 返回给原调用方。on_leave 不参与（尾跳没有可记账的返回边）。重复安装到同一目标时
 * replacement 必须相同（否则返回负的 ALB_REPLACE_ALREADY_REPLACED）。
 * 返回 listener id(>= 1) 或负错误码。卸载用 AlbatrossUnHookInstrument / AlbatrossUnHook。
 */
API long AlbatrossHookTailReplace(void *address, void *replace_func,
    enter_listener on_enter, void *user_data, int instrumentFlags);

/*
 * 库加载通知(由 dlopen 触发)。触发器:
 *  - Android: bionic linker 的 do_dlopen(dlopen/android_dlopen_ext/__loader_dlopen
 *    都汇入该函数);
 *  - Linux(glibc): libc 的 dlopen/dlmopen(glibc >= 2.34 起 dl* 全部并入 libc)。
 * 通知在真实 dlopen 成功返回之后、dlopen 返回其调用方之前, 由调用线程同步分发;
 * 此时加载器锁已释放, 回调里可以安全地做 ELF 解析、安装 hook 等操作。
 * 无法安装触发器的环境(如无 libc/linker 的进程)注册返回负值。
 */
typedef int (*library_load_listener)(const char *lib_name, void *handle, int flags,
    void *user_data);

/* lib_filter 非空时只回调请求名包含该子串的库加载; 返回监听 id(>= 0)或负错误码。
 * 回调返回非 0 继续监听, 返回 0 自动注销(回调自身的 user_data 由调用方清理)。 */
API long AlbatrossRegisterLibraryCallback(const char *lib_filter,
    library_load_listener listener, void *user_data);

/* 注销监听。返回后不会再分发新事件, 但可能有一次已进入分发的回调正在执行,
 * 因此不要在注销后立即释放 user_data(可在回调返回后再释放)。 */
API int AlbatrossUnregisterLibraryCallback(long id);

/*
 * 延迟 hook: 目标库尚未加载时先登记, 库被 dlopen 加载后自动解析符号并安装,
 * 安装完成早于 dlopen 返回其调用方; 注册时库已加载则在注册调用内同步安装。
 * lib_name 对进程 maps 路径做子串匹配(如 "libfoo.so")。
 *
 * 完成回调 state 取值 ALB_DELAYED_APPLIED / ALB_DELAYED_FAILED, 在触发线程上
 * 同步执行(注册时已安装则在注册调用内执行); 成功时 symbol_address 与 backup
 * 有效(替换型 backup 为原函数跳板, 插桩型 backup 恒为 0), 失败时均为 0。
 * 回调里可以调用框架 API(含取消本条目), 但不要再 dlopen。
 * user_data 同时作为插桩型 hook 的 instrument data(enter/leave 监听器的第二个参数)。
 * 每个延迟 hook 只生效一次: 目标被 dlclose 后重新加载不会自动重挂。
 */
enum {
  ALB_DELAYED_PENDING = 0,
  ALB_DELAYED_APPLIED = 1,
  /* 库已加载但符号未找到/不可 hook, 或 hook 安装失败 */
  ALB_DELAYED_FAILED = 2,
};

enum {
  ALB_DELAYED_ERR_ARG = -1,
  /* 目标库未加载且当前环境无法安装加载触发器 */
  ALB_DELAYED_ERR_TRIGGER = -2,
  ALB_DELAYED_ERR_MEMORY = -3,
};

typedef void (*delayed_hook_callback)(long id, int state, void *symbol_address,
    void *backup, void *user_data);

API long AlbatrossHookFuncDelayed(const char *lib_name, const char *symbol_name,
    void *replace_func, delayed_hook_callback on_result, void *user_data);

/* 语义同 AlbatrossHookInstrument（含 on_leave 的 NULL 约定与"只对函数入口站点生效"，
 * 见上面的长注释）：不需要 leave 就传 NULL，别传空实现。 */
API long AlbatrossHookInstrumentDelayed(const char *lib_name, const char *symbol_name,
    enter_listener on_enter, leave_listener on_leave, DetachCallback on_detach,
    delayed_hook_callback on_result, void *user_data, int instrumentFlags);

/*
 * 按偏移登记延迟 hook: 目标符号拿不到(ID 里只看到地址/未导出符号)时用。
 * offset 为 ELF 虚拟地址(IDA/Ghidra/readelf 里看到的 vaddr), 实际挂钩地址 =
 * 模块基址 + offset; 模块基址与 AlbEnumerateModules 回调给出的地址一致。
 * 库已加载时可先 AlbDlsym 拿到符号地址再减模块基址得到 offset。
 * 其余语义(安装时机/状态/取消/回调)与按符号名的版本完全一致。
 */
API long AlbatrossHookFuncDelayedOffset(const char *lib_name, unsigned long offset,
    void *replace_func, delayed_hook_callback on_result, void *user_data);

/* 按偏移观测（多为函数中段）：on_enter 必需，on_leave **几乎总是应该传 NULL**
 * （中段站点上留不到 leave，注册它只会让派发层白装一个到不了的陷阱）。 */
API long AlbatrossHookInstrumentDelayedOffset(const char *lib_name, unsigned long offset,
    enter_listener on_enter, leave_listener on_leave, DetachCallback on_detach,
    delayed_hook_callback on_result, void *user_data, int instrumentFlags);

/* 状态查询; 未知 id 返回 ALB_DELAYED_ERR_ARG, 未解析地址/备份返回 0 */
API int AlbatrossGetDelayedHookState(long id);

API void *AlbatrossGetDelayedHookAddress(long id);

API void *AlbatrossGetDelayedHookBackup(long id);

/* 取消: 等待中直接移除; 已安装则先卸载再移除。0 成功。 */
API int AlbatrossCancelDelayedHook(long id);

/*
 * ---- PLT hook（GOT/导入表 hook, 移植 bytehook 的 manual 模式）----
 *
 * 与 AlbatrossHookFunc（改目标函数入口的代码页）不同, PLT hook 改写的是
 * **caller 模块自己的 GOT 槽**: 只影响该 so 经导入表发出的调用, 不动被调方的
 * 代码, 天然不受 W^X/禁 RWX 的 seccomp 策略限制。适合"分析某个 so 的行为":
 * 钩它调用的 libc/libfoo 函数、观测/改写参数与返回值、按 so 精确限定范围。
 * 机制、与 hookFunc 的分工与限制见 doc/architecture/plt-hook.md。
 *
 * 语义(对齐 bytehook):
 *  - caller_path_name: 目标 caller 模块。不含 '/' 时按 basename 后缀匹配
 *    (如 "libfoo.so"), 含 '/' 时要求全等; callee_path_name 同规则、可传 NULL
 *    (非空时只钩"槽位确实解析到该模块"的导入, 处理同名多实现/namespace)。
 *  - AlbPltHookSingle 绑定第一个匹配的已加载模块; 未加载则挂起等待, 库被
 *    dlopen 后自动安装(早于 dlopen 返回其调用方)。Partial/All 作用于当前全部
 *    匹配模块, 并同样覆盖之后加载的模块。
 *  - 同一 (模块, 符号) 同时只允许一个 PLT 钩: 后到的任务对该模块报
 *    ALB_PLT_ERR_DUP。"模块没导入该符号"对 Partial/All 静默跳过, 对 Single 报
 *    ALB_PLT_ERR_NO_SYMBOL。
 *  - hooked 回调对**每个生效的 caller 模块**各触发(两阶段, 见下)。
 *  - unhook 把 GOT 写回原值; 恢复前校验模块仍在原 path+基址、槽值仍是本任务装
 *    的代理(库已卸载/被外力改过就跳过, 不误写)。
 *  - 主可执行体、匿名映射、框架自身库不会被钩(同 bytehook)。主可执行体的识别不
 *    只看 dlpi_name: bionic 上它不是空串(glibc 是), 另按 auxv 的 AT_PHDR 比对
 *    phdr 地址。
 *
 * 两阶段回调(原函数地址的交付时序, 重要):
 *  1. status == ALB_PLT_STATUS_ORIG_ADDR: 发生在**写 GOT 之前**, prev_func =
 *     该模块槽位原本的目标(原函数)。写完后代理随时可能被执行, 所以**必须在这次
 *     回调里立刻把 prev_func 存好**(通常存进全局变量), 代理里才能调原函数。
 *  2. status == ALB_PLT_OK 或 ALB_PLT_ERR_*: 该模块的最终结果, prev_func 仍是
 *     原函数。写失败时只有第一阶段回调有效(此时 GOT 未被改写)。
 *
 * 回调在框架锁内执行: 可以再调 AlbPlt* API(同线程可重入), 但不要跨线程等待
 * 另一个持锁路径; 回调里调原函数是安全的(不取框架锁)。
 *
 * 支持的槽位: .rel.plt(JUMP_SLOT) 与 .rel.dyn(GLOB_DAT/ABS, 含 APS2 压缩格式;
 * 即 .data.rel.ro 里的函数指针这类"数据里的导入地址"也可被钩)。glibc 懒绑定
 * 未解析的槽位也能钩: orig 用符号解析出的真身(Android/bionic 恒 eager)。
 *
 * **延迟语义(与 AlbatrossHookFuncDelayed 同一模式)**: 三种入口都是"目标库未加载
 * 就先登记, 加载后自动安装"——caller 还没加载时任务挂起(不报错、不回调; 只有装不上
 * 加载通知的静态环境才报 ALB_PLT_ERR_TRIGGER), 该 so 被 dlopen 时在 **dlopen 返回
 * 其调用方之前**完成安装, 因此它的第一次调用就已被接管; 库被 dlclose 后重新加载也会
 * 重新安装(比 AlbatrossHookFuncDelayed 的"只生效一次"更强); callee_path_name 指定的
 * 库晚于 caller 加载时同样会补解析。**不需要单独的 delayed API**。
 *
 * 与其它 hook 层的关系: 与 AlbatrossHookFunc / AlbatrossHookInstrument(入口补丁)
 * **完全独立、可叠加**——同一符号两层同时钩住时 PLT 层只影响该 so 的导入调用、入口层
 * 影响全进程, 互不干扰; 与 Java 方法 hook 无交集(Java 方法调用与 Java→native 调用都
 * 不经 PLT)。不支持"按偏移"登记: PLT 槽本身就按导入符号名定位(名字一定在 .dynsym 里)。
 *
 * 返回值: AlbPltHook* 返回 stub(失败为 NULL: 参数非法/内存不足), 具体到模块的
 * 结果经 hooked 回调给出; AlbPltUnhook 0 = 成功。
 */
typedef void *AlbPltStub;

/* hooked 回调(两阶段语义见上) */
typedef void (*alb_plt_hooked_callback)(AlbPltStub stub, int status_code,
    const char *caller_path_name, const char *sym_name, void *new_func, void *prev_func,
    void *arg);

/* Partial 的 caller 过滤: 返回非 0 = 对该 caller 模块装钩 */
typedef int (*alb_plt_caller_filter)(const char *caller_path_name, void *arg);

enum {
  ALB_PLT_OK = 0,
  /* 回调第一阶段状态(非错误): prev_func = 该模块槽位原目标, 必须在回调里存好 */
  ALB_PLT_STATUS_ORIG_ADDR = 1,
  ALB_PLT_ERR_ARG = -1,
  ALB_PLT_ERR_MEMORY = -2,
  /* 模块没导入该符号(或 ELF 解析失败/懒绑定槽位解析不出真身) */
  ALB_PLT_ERR_NO_SYMBOL = -3,
  /* 指定了 callee_path_name, 但槽位解析目标不是它(同名多实现/namespace) */
  ALB_PLT_ERR_CALLEE = -4,
  /* 该 (模块, 符号) 已被另一个 PLT 钩占用 */
  ALB_PLT_ERR_DUP = -5,
  /* mprotect 翻写权限失败 */
  ALB_PLT_ERR_PROT = -6,
  /* 写入/写后处理失败 */
  ALB_PLT_ERR_WRITE = -7,
  /* 装不上 dlopen 加载通知(无 linker 的静态进程): 新加载 so 不会自动补钩 */
  ALB_PLT_ERR_TRIGGER = -8,
  /* 模块在忽略名单(匿名映射/自身库/用户 AlbPltAddIgnore) */
  ALB_PLT_ERR_IGNORED = -9,
};

API AlbPltStub AlbPltHookSingle(const char *caller_path_name, const char *callee_path_name,
    const char *sym_name, void *new_func, alb_plt_hooked_callback hooked, void *hooked_arg);

API AlbPltStub AlbPltHookAll(const char *callee_path_name, const char *sym_name, void *new_func,
    alb_plt_hooked_callback hooked, void *hooked_arg);

API AlbPltStub AlbPltHookPartial(alb_plt_caller_filter caller_filter, void *caller_filter_arg,
    const char *callee_path_name, const char *sym_name, void *new_func,
    alb_plt_hooked_callback hooked, void *hooked_arg);

/* 卸载并恢复 GOT。返回 0 成功; ALB_PLT_ERR_ARG = stub 非法(含重复卸载)。 */
API int AlbPltUnhook(AlbPltStub stub);

/* 追加 caller 忽略名单(匹配规则同 caller_path_name); 只影响之后的应用。0 成功。 */
API int AlbPltAddIgnore(const char *caller_path_name);

/*
 * ---- 系统调用扫描 / hook（v1 扫描 + v2 条件 hook）----
 *
 * 与 PLT hook / 入口 hook 都不同：这一层直接找**代码里的系统调用指令**
 * （arm64 `svc #0`、arm32 `svc #0`(ARM/Thumb)、x86-64 `syscall`、i386 `int 0x80`），
 * 可遍历模块的可执行段并给出 module/offset/系统调用号，再按条件对命中的指令装
 * 入口插桩 hook（回调里可读/改运行期 nr 与参数）。
 *
 * v1（扫描）：
 *   - 默认只扫链接器枚举到的 file-backed 模块（PT_LOAD+PF_X）；没有链接器表时
 *     退回 /proc/self/maps 的可执行映射。
 *   - 系统调用号是**静态推断**：向前看有限条指令（movz/movk/mov/ldr pc 字面量等），
 *     推不出为 ALB_SYSCALL_NR_UNKNOWN；判断是启发式，不是完整数据流。
 *   - 回调里的 site->module 指向链接器/maps 内部内存，**只在回调期间有效**；
 *     需要留存请拷贝 module_base 与 offset。
 *   - 扫描在 dl_iterate_phdr 的持有期内执行：回调里不要 dlopen、不要大量分配
 *     （锁序死锁，见 doc/pitfalls/pitfall-syscall-scan-linker-lock-20261022.md）。
 *
 * v2（条件 hook）：
 *   - hook 落在系统调用指令本身：实现复用 AlbatrossHookInstrument 的 enter-only
 *     插桩（框架自动把中段站点降级为 enter-only），回调可 SetNumber/SetArgument
 *     改本次系统调用的行为；**本轮没有返回后回调（on_leave 必须 NULL）**，也不能
 *     跳过系统调用。
 *   - 回调在目标线程上同步执行；不要在里面阻塞、分配大量内存或调用会重入的 hook API。
 *   - 站点必须能被入口插桩重定位：arm64 需要 ±128MB 内近切片（4 字节 B），
 *     Thumb 按 4/6 字节补丁；装不上返回 ALB_SYSCALL_ERR_HOOK。
 *   - 同一地址只允许一个 syscall hook（重复返回 ALB_SYSCALL_ERR_DUP）。
 */

#define ALB_SYSCALL_NR_UNKNOWN (-1L)

enum {
  ALB_SYSCALL_ARCH_ARM64 = 0,
  ALB_SYSCALL_ARCH_ARM = 1,
  ALB_SYSCALL_ARCH_THUMB = 2,
  ALB_SYSCALL_ARCH_X86_64 = 3,
  ALB_SYSCALL_ARCH_I386 = 4,
};

enum {
  ALB_SYSCALL_SCAN_DEFAULT = 0,
  /* 只报能静态推断出系统调用号的站点（arm32 Thumb 恒按此口径：无 r7 约束时
   * 0xdf?? 在数据里误报率过高） */
  ALB_SYSCALL_SCAN_KNOWN_ONLY = 1u << 0,
  /* 额外扫无文件背书的可执行映射（JIT/vdso/匿名代码；默认跳过 jit-code-cache
   * 与框架生成的跳板） */
  ALB_SYSCALL_SCAN_ANON = 1u << 1,
  /* 跳过框架自身模块（按 dladdr(&AlbSyscallScan) 的 dli_fbase 识别） */
  ALB_SYSCALL_SCAN_SKIP_SELF = 1u << 2,
};

enum {
  ALB_SYSCALL_SCAN_CONTINUE = 0,
  ALB_SYSCALL_SCAN_STOP = 1,
  /* 仅 AlbSyscallHookScan 使用：对该站点装 hook */
  ALB_SYSCALL_SCAN_HOOK = 2,
};

enum {
  ALB_SYSCALL_OK = 0,
  ALB_SYSCALL_ERR_ARG = -1,
  ALB_SYSCALL_ERR_MODULE = -2,
  ALB_SYSCALL_ERR_IO = -3,
  /* 地址上不是系统调用指令 */
  ALB_SYSCALL_ERR_NOT_SITE = -4,
  /* 该地址已有一个 syscall hook */
  ALB_SYSCALL_ERR_DUP = -5,
  /* 入口插桩装不上（重定位/近切片/权限） */
  ALB_SYSCALL_ERR_HOOK = -6,
  /* 当前架构/选项不支持（含 on_leave != NULL） */
  ALB_SYSCALL_ERR_UNSUPPORTED = -7,
  ALB_SYSCALL_ERR_NOMEM = -8,
};

typedef struct AlbSyscallSite {
  /* 模块名（dlpi_name；主可执行体为空串；maps 兜底路径为映射路径/anon 名）。
   * **只在扫描回调期间有效**。 */
  const char *module;
  /* 模块基址（dlpi_addr；maps 兜底路径为映射起点）。 */
  void *module_base;
  /* 指令运行时地址（Thumb 已剥掉 bit0）。 */
  void *address;
  /* address - module_base。 */
  unsigned long offset;
  /* 静态推断的系统调用号；推断不出 = ALB_SYSCALL_NR_UNKNOWN。 */
  long number;
  /* ALB_SYSCALL_ARCH_* */
  unsigned int arch;
  /* 指令字节数（arm64/ARM = 4，Thumb/x86 = 2）。 */
  unsigned short size;
  /* number 是否为静态推断（1）还是运行期由寄存器携带（0）。 */
  unsigned char resolved;
} AlbSyscallSite;

/* 返回 ALB_SYSCALL_SCAN_CONTINUE / ALB_SYSCALL_SCAN_STOP */
typedef int (*AlbSyscallScanCallback)(const AlbSyscallSite *site, void *user_data);

/* 扫描已加载模块的系统调用站点。module_filter 为 dlpi_name 子串（NULL/空=全部）。
 * 返回站点数(>=0)或负错误码。回调返回 STOP 时提前结束并返回已报数量。 */
API long AlbSyscallScan(const char *module_filter, unsigned int flags,
    AlbSyscallScanCallback callback, void *user_data);

/* 检查单个地址是不是系统调用站点并推断号；1=是，0=不是，<0=错误。
 * site_out->module 置 NULL（该 API 不保证模块名字符串生命周期），其余字段有效。 */
API int AlbSyscallInspect(const void *address, AlbSyscallSite *site_out);

typedef struct AlbSyscallContext AlbSyscallContext;

/* syscall hook 回调（on_enter）：在系统调用指令执行前同步调用。
 * 可通过 AlbSyscallContextSetNumber/SetArgument/SetRegister 修改本次调用。 */
typedef void (*AlbSyscallHookCallback)(AlbSyscallContext *context, void *user_data);

typedef struct AlbSyscallHookScanOptions {
  /* 必须填 sizeof(AlbSyscallHookScanOptions)（后续追加字段用 size 判定） */
  unsigned int struct_size;
  const char *module_filter;
  unsigned int scan_flags;
  /* 条件回调：返回 ALB_SYSCALL_SCAN_HOOK 才装钩，CONTINUE 跳过，STOP 结束扫描 */
  AlbSyscallScanCallback decide;
  void *decide_user_data;
  AlbSyscallHookCallback on_enter;
  /* 本轮不支持：非 NULL 返回 ALB_SYSCALL_ERR_UNSUPPORTED */
  AlbSyscallHookCallback on_leave;
  void *hook_user_data;
  /* 预留，0 */
  unsigned int hook_flags;
  /* 可选：每个成功安装的 hook id 依次写入这里（capacity 为数组长度）。
   * 不传就只能用 AlbSyscallUnhookAll 统一卸载。 */
  long *out_hook_ids;
  int out_hook_id_capacity;
  /* 可选：装钩失败计数（扫描结束回填） */
  int *out_failed;
} AlbSyscallHookScanOptions;

/* 按条件批量装钩。返回成功安装数(>=0)或负错误码；地址在扫描结束后才装钩
 * （避免在 dl_iterate_phdr 持锁期间分配/装钩）。 */
API long AlbSyscallHookScan(const AlbSyscallHookScanOptions *options);

/* 对单个站点装 hook，返回 hook id(>=1) 或负错误码。
 * site 只使用 address/arch（module 可已失效）；on_leave 必须为 NULL。 */
API long AlbSyscallHookSite(const AlbSyscallSite *site, AlbSyscallHookCallback on_enter,
    AlbSyscallHookCallback on_leave, void *user_data, unsigned int flags);

/* 按地址装 hook（内部先 AlbSyscallInspect 判定，Thumb 自动处理 bit0）。 */
API long AlbSyscallHookAddress(void *address, AlbSyscallHookCallback on_enter,
    AlbSyscallHookCallback on_leave, void *user_data, unsigned int flags);

API int AlbSyscallUnhook(long hook_id);
API int AlbSyscallUnhookAll(void);

/* hook 回调内访问器。GetNumber 读当前架构的系统调用号寄存器
 * （arm64 x8 / arm32 r7 / x86-64 rax / i386 eax）；Set 写回后本次系统调用生效。
 * GetArgument 的 nth 为 0..5（第 0 个参数在 arm64 是 x0、x86-64 是 rdi）。 */
API unsigned long AlbSyscallContextGetNumber(AlbSyscallContext *context);
API int AlbSyscallContextSetNumber(AlbSyscallContext *context, unsigned long number);
API unsigned long AlbSyscallContextGetArgument(AlbSyscallContext *context, int nth);
API int AlbSyscallContextSetArgument(AlbSyscallContext *context, int nth, unsigned long value);
/* 按名读写任意通用寄存器（x0-x30/fp/lr/sp/pc/nzcv 等，见平台文档） */
API unsigned long AlbSyscallContextGetRegister(AlbSyscallContext *context, const char *name);
API int AlbSyscallContextSetRegister(AlbSyscallContext *context, const char *name,
    unsigned long value);
API const AlbSyscallSite *AlbSyscallContextGetSite(AlbSyscallContext *context);
API void *AlbSyscallContextGetUserData(AlbSyscallContext *context);

API unsigned long AlbatrossGetNthArgument(InvocationContext *invocationContext, int nth);

API unsigned long AlbatrossGetRegValue(InvocationContext *invocationContext, int reg);

API unsigned long AlbatrossGetNamedRegValue(InvocationContext *invocationContext, const char *regName);

API unsigned long AlbatrossGetResult(InvocationContext *invocationContext);

API unsigned long AlbatrossGetSP(InvocationContext *invocationContext);

API void AlbatrossSetNthArgument(InvocationContext *invocationContext, int nth, unsigned long value);

API void AlbatrossSetRegValue(InvocationContext *invocationContext, int nth, unsigned long value);

API void AlbatrossSetNamedRegValue(InvocationContext *invocationContext, const char *regName, unsigned long value);

API void AlbatrossSetReturnResult(InvocationContext *invocationContext, unsigned long long value);

API void AlbatrossSetUserData(InvocationContext *invocationContext, void *data);

API void *AlbatrossGetUserData(InvocationContext *invocationContext);

API void *AlbatrossGetFunc(InvocationContext *invocationContext);

API void AlbatrossDestroy();


API int AlbatrossAndroidInit(void *env/*JNIEnv*/, void *Albatross/*jclass*/);

API int AlbatrossOceanInit(void *env/*JNIEnv*/, void *ocean_tracer/*jclass*/);

API  int android_init_native(void *env, void *art_handler, int method_count);

API int
android_load_dex(const char *dex_path, const char *lib_path, const char *register_class, const char *class_name,
    int flags, const char *loaderSymbolName, const char *parma1, int param2);

/* android_load_jvm 的 flags */
enum {
  /* 只解释执行（-Xint）：禁用 JIT/AOT，行为确定，也是 art_runner 的历史默认 */
  JVM_FLAG_INTERPRETER_ONLY = 1,
  /* -verbose:jni -verbose:gc */
  JVM_FLAG_VERBOSE = 2,
  /* -Xcheck:jni（很慢，仅排查用） */
  JVM_FLAG_CHECK_JNI = 4,
  /* -Xdebug -XjdwpProvider:internal，JDWP 端口固定 12346（server=y, suspend=n） */
  JVM_FLAG_DEBUG = 8,
  /* 创建后立即 FindClass("qing/albatross/core/Albatross") 并注册 Java 侧 native
   * (等价 art_runner 里的 AlbatrossAndroidInit 调用)；classpath 里没有该类的
   * 宿主不要带这个 flag（返回 JVM_AGENT_NOT_FOUND）。 */
  JVM_FLAG_INIT_AGENT = 16,
};

/*
 * 在没有 Java VM 的进程里创建/加载 JVM（仅 Android，且宿主必须是动态链接的
 * 构建；静态构建返回 JVM_NOT_SUPPORT）。
 *
 * 语义与 art_runner 的流程一致：
 *   dlopen(libart) + dlopen(libandroid_runtime) → JNI_CreateJavaVM →
 *   registerFrameworkNatives → (可选) AlbatrossAndroidInit →
 *   android_init_native(nullptr, art_handler, 1)
 * 成功后 Thread::GetVM()/get_current_jniEnv() 可用，android_load_dex /
 * android_load_plugin 等 Java 能力随之可用；进程里已有 VM 时直接返回
 * JVM_ALREADY_LOADED（幂等）。
 *
 *   libart_path   : 空/NULL 用设备默认 "libart.so"
 *   classpath     : JVM classpath（':' 分隔，可以是 dex/apk/jar），空则不带
 *   library_path  : -Djava.library.path（System.loadLibrary 的查找目录），空则不带
 *   flags         : JVM_FLAG_*
 * 返回值见 src/injector/injector.h 的 JvmLoadResult。
 *
 * 实现内部依赖 libart 从主可执行文件引用的 sigchain 符号，本库已导出
 * （src/android/sigchain.cpp）；前提是该库对 libart 可见（测试程序里是主可执行
 * 文件的依赖链，注入场景是 dlopen 的 caller group）。见
 * doc/jvm_in_native_process.md 与 doc/pitfalls/pitfall-libart-sigchain-20261003.md。
 */
API int android_load_jvm(const char *libart_path, const char *classpath, const char *library_path, int flags);

API void *get_current_jniEnv();


/* ===========================================================================
 * Java 方法 hook（C/C++ 回调）
 *
 * 把任意 Java 方法（非 native / 非 abstract / 非代理类 / 非构造器）的调用交给
 * C/C++ 回调：先跑 on_enter（可读写参数、返回 0 可跳过原方法），随后框架执行原
 * 方法（也可在回调里用 AlbJavaCallFrameInvokeOriginal 自己控制时机），最后跑
 * on_leave（可读写返回值、可替换待抛出的异常）。语义与 Java 侧
 * Albatross.hookMethod(Member, MethodHookCallback) 一致，只是回调在 C 侧。
 *
 * 机制（为什么这样安全）：引擎仍是 dynamic_hook 的 quick-ABI trampoline，尾跳到
 * Java 桥方法 MethodCallHook.jBridge* 再进 JNI native nDispatch*；C 回调就运行在
 * 那个 JNI native 里（合法 JNIEnv + ART 自建的过渡帧 + 局部引用帧），与普通
 * JNI native 调 C 辅助函数同型。**不要**试图把 C 函数指针直接塞进 trampoline 的
 * 桥入口 —— 那样没有 ART 托管的过渡帧，会 SuspendAll 永等 / GC 栈遍历解析假帧
 * （见 doc/architecture/java-hook.md 与
 * doc/pitfalls/pitfall-rpc-stub-gc-stall-20261031.md）。
 *
 * 前置条件：目标进程里 Albatross.init 已跑过（框架 Java 类已注册），否则返回
 * ALB_JAVA_HOOK_ERR_NO_VM。同一方法可叠加多个 hook（C 与 Java 混合亦可），按
 * 返回的 hook id 卸载。
 *
 * 参数索引约定：实例方法 index 0 = this，静态方法 index 0 = 第一个参数。
 * bool/byte/char/short 统一用 Int 访问器（引擎内部同槽）。
 * 引用参数的句柄归引擎所有（全局引用），回调里**不要** DeleteLocalRef /
 * DeleteGlobalRef；要跨调用持有请自行 NewGlobalRef 一份。回调里自建的局部引用
 * 由分发时的局部帧统一释放，无需手动清理。
 *
 * CModule 脚本里：include <albatross.h> 与本库提供的 <jni.h>（C 形式
 * (*env)->CallObjectMethod(env, ...)），JNIEnv* 由 AlbJavaCallFrameGetEnv 取。
 * =========================================================================== */

/* 一次 Java 方法调用的现场；只在回调执行期间有效，不要跨调用保存。 */
typedef struct AlbJavaCallFrame AlbJavaCallFrame;

typedef struct AlbJavaHookCallback {
  /* 原方法执行前调用。返回 0 = 跳过原方法（保留当前 result/throwable），
   * 非 0 = 继续执行原方法。可为 NULL（等价恒允许执行原方法）。 */
  int (*on_enter)(AlbJavaCallFrame *frame, void *user_data);

  /* 原方法执行后调用（on_enter 跳过、原方法抛异常时同样会调用），可为 NULL。 */
  void (*on_leave)(AlbJavaCallFrame *frame, void *user_data);
} AlbJavaHookCallback;

typedef struct AlbJavaHookOptions {
  /* = sizeof(AlbJavaHookOptions)（向前兼容：老库只读这个大小范围内的字段）。 */
  unsigned int size;

  /* "com/foo/Bar" 或 "com.foo.Bar"。 */
  const char *class_name;

  /* 方法名；"<init>"/"<clinit>" 不支持（构造器 hook 需 Java 侧 mirror hook）。 */
  const char *method_name;

  /* JNI 描述符，如 "(ILjava/lang/String;)I"。
   * NULL = 按方法名唯一匹配（同名重载不止一个时返回 ALB_JAVA_HOOK_ERR_AMBIGUOUS）。 */
  const char *signature;

  /* jobject（ClassLoader），可为 NULL：依次尝试 FindClass、线程 context loader、
   * ActivityThread 的 app loader、已加载类扫描。 */
  void *class_loader;

  const AlbJavaHookCallback *callback;

  void *user_data;

  /* ALB_JAVA_HOOK_* 位。 */
  unsigned int flags;
} AlbJavaHookOptions;

/* AlbJavaHookOptions.flags / AlbJavaHookMember 的 flags */
enum {
  /* 不做调用方内联防护：装钩更快，但装钩前已把目标内联进调用方的副本看不到 hook。
   * （debuggable 进程里 ART 整体关内联，这一项会被自动跳过，不需要手设。） */
  ALB_JAVA_HOOK_NO_INLINE_PREVENT = 1,
  /* 静态方法装钩前不强制声明类可见初始化 */
  ALB_JAVA_HOOK_NO_CLASS_INIT = 2,
  /* 回调承诺"不建局部引用"：跳过分发里的 PushLocalFrame/PopLocalFrame（省两次 ART 调用）。
   * 回调仍可用 JNI，但别在回调里循环创建局部引用（JNI 只保证 16 个默认容量）。 */
  ALB_JAVA_HOOK_NO_LOCAL_FRAME = 4,
};

/* AlbJavaHookMethod / AlbJavaHookMember 的返回码（成功返回 > 0 的 hook id） */
enum {
  ALB_JAVA_HOOK_OK = 0,
  ALB_JAVA_HOOK_ERR_ARG = -1,          /* 参数不合法（空指针/空名字/size 过小） */
  ALB_JAVA_HOOK_ERR_NO_VM = -2,        /* 无可用 JVM，或框架 Java 类未注册（init 未跑） */
  ALB_JAVA_HOOK_ERR_CLASS = -3,        /* 类找不到 */
  ALB_JAVA_HOOK_ERR_METHOD = -4,       /* 方法找不到 */
  ALB_JAVA_HOOK_ERR_AMBIGUOUS = -5,    /* signature == NULL 且同名重载不止一个 */
  ALB_JAVA_HOOK_ERR_UNSUPPORTED = -6,  /* native/abstract/代理方法、构造器/字段、pre-M softfp */
  ALB_JAVA_HOOK_ERR_INSTALL = -7,      /* 引擎安装失败（原因见 logcat 的 AlbatrossDyn/albatross） */
  ALB_JAVA_HOOK_ERR_NO_MEMORY = -8,    /* 存活 hook 登记表已满（上限 256 个并发 C hook） */
  ALB_JAVA_HOOK_ERR_BUSY = -9,         /* 卸载成功但仍有在途调用（user_data 需继续有效） */
  /* 调用线程上已有 pending exception（调用方自己没清）：fail-closed，什么都没装。
   * 类解析/反射会抛第二个异常，而 ART 对此是 LOG(FATAL)（见 "主动调用 Java" 段的
   * 异常说明与 doc/pitfalls/pitfall-java-detach-pending-exception-20261116.md）。 */
  ALB_JAVA_HOOK_ERR_PENDING = -10,
  /* 当前进程是 fork 出来的子进程（例如 cmodule_run_isolated）：父进程 ART 运行时的
   * 线程与锁在子进程里均已失效，调用 JNI/装 Java hook 会死锁或崩溃，直接 fail-closed。 */
  ALB_JAVA_HOOK_ERR_FORKED = -11,
};

/* 返回值类型码（AlbJavaCallFrameGetReturnType），与 Java 侧 ReturnType 一致 */
enum {
  ALB_JAVA_RET_VOID = 0,
  ALB_JAVA_RET_BOOL = 1,
  ALB_JAVA_RET_CHAR = 2,
  ALB_JAVA_RET_BYTE = 3,
  ALB_JAVA_RET_SHORT = 4,
  ALB_JAVA_RET_INT = 5,
  ALB_JAVA_RET_FLOAT = 6,
  ALB_JAVA_RET_LONG = 7,
  ALB_JAVA_RET_DOUBLE = 8,
  ALB_JAVA_RET_OBJECT = 9,
};

/* 按类名/方法名/描述符装 hook。成功返回 > 0 的 hook id，失败返回负的错误码。
 * id 恒为正的 64 位值（32 位进程里 record 指针按无符号扩宽，不会因为符号位变负），
 * 卸载时原样交回 AlbJavaUnhook。
 *
 * 命名解析边界：带 signature 时走 JNI Get(Static)MethodID，会沿父类查找 ⇒ 命中
 * 继承方法的**声明**方法（对该方法的所有子类调用都生效）；signature == NULL 时沿
 * 类层次（本类 → 父类 → 接口，深度上限 16）查找唯一匹配，跳过合成/桥方法，且同
 * 参数签名的父类/接口被覆写方法不视为重载歧义（保留最派生的实现）；存在不同参
 * 数签名的重载时返回 ALB_JAVA_HOOK_ERR_AMBIGUOUS。 */
API long long AlbJavaHookMethod(const AlbJavaHookOptions *options);

/* 对已有的 java.lang.reflect.Member 装 hook（member 是 jobject，必须是 Method：
 * 构造器/字段返回 ALB_JAVA_HOOK_ERR_UNSUPPORTED）。参数类型与返回值类型由反射读出，
 * 适合已经持有 Member / jmethodID 的 C++ 插件。 */
API long long AlbJavaHookMember(void *member, const AlbJavaHookCallback *callback,
    void *user_data, unsigned int flags);

/* 卸载一个 hook。0 = 成功；ALB_JAVA_HOOK_ERR_ARG = 不是本 API 装出来的 id（含重复
 * 卸载）；ALB_JAVA_HOOK_ERR_BUSY = 已卸载但仍有在途调用（内部最多等 1s），此时回调
 * 可能还会再被调用，user_data 必须继续有效。 */
API int AlbJavaUnhook(long long hook_id);

/* 把本进程里通过本 API 装的全部 C hook 都卸掉，返回卸载条数（每个的有界等待各 1s）。
 * **作用域是进程级**（不区分是哪个插件/CModule 装的）：只适合"模块卸载/进程收尾"这种
 * 独占场景；多插件共存时请各自记录 id 用 AlbJavaUnhook，别用它。 */
API int AlbJavaUnhookAll(void);

/* ---- 调用现场访问（仅在 on_enter / on_leave 内有效） ---- */

/* 当前线程的 JNIEnv*（就是分发所在 JNI native 的 env）。 */
API void *AlbJavaCallFrameGetEnv(AlbJavaCallFrame *frame);

/* 目标方法的声明类（jclass，全局引用）。 */
API void *AlbJavaCallFrameGetDeclaringClass(AlbJavaCallFrame *frame);

/* 实例方法的 this（jobject，全局引用）；静态方法返回 NULL。 */
API void *AlbJavaCallFrameGetThis(AlbJavaCallFrame *frame);

/* 参数槽数量（实例方法含 this）。 */
API int AlbJavaCallFrameGetParamCount(AlbJavaCallFrame *frame);

/* 非 0 = 静态方法。 */
API int AlbJavaCallFrameIsStatic(AlbJavaCallFrame *frame);

/* 返回类型码 ALB_JAVA_RET_*。 */
API int AlbJavaCallFrameGetReturnType(AlbJavaCallFrame *frame);

/* 读参数：bool/byte/char/short 用 Int；引用用 Object（jobject，全局引用）。
 * frame 为空、index 越界、或**槽的实际类型与访问器不匹配**时返回 0 / NULL（不读垃圾；
 * 例如对 long 参数调 GetParamInt 得到 0）。 */
API int AlbJavaCallFrameGetParamInt(AlbJavaCallFrame *frame, int index);
API long long AlbJavaCallFrameGetParamLong(AlbJavaCallFrame *frame, int index);
API float AlbJavaCallFrameGetParamFloat(AlbJavaCallFrame *frame, int index);
API double AlbJavaCallFrameGetParamDouble(AlbJavaCallFrame *frame, int index);
API void *AlbJavaCallFrameGetParamObject(AlbJavaCallFrame *frame, int index);

/* 写参数（改的是即将传给原方法的 quick-ABI 现场）。Object 会转成全局引用保存。
 * 类型不匹配 / index 越界时是空操作（不会把指针写进 4 字节的 int 槽）。 */
API void AlbJavaCallFrameSetParamInt(AlbJavaCallFrame *frame, int index, int value);
API void AlbJavaCallFrameSetParamLong(AlbJavaCallFrame *frame, int index, long long value);
API void AlbJavaCallFrameSetParamFloat(AlbJavaCallFrame *frame, int index, float value);
API void AlbJavaCallFrameSetParamDouble(AlbJavaCallFrame *frame, int index, double value);
API void AlbJavaCallFrameSetParamObject(AlbJavaCallFrame *frame, int index, void *value);

/* 写返回值（on_enter 里跳过原方法时用，或 on_leave 里覆盖原结果）。
 * bool/byte/char/short 用 Int；float/double 各用对应版本（与 GetReturnType 对齐）。 */
API void AlbJavaCallFrameSetResultInt(AlbJavaCallFrame *frame, int value);
API void AlbJavaCallFrameSetResultLong(AlbJavaCallFrame *frame, long long value);
API void AlbJavaCallFrameSetResultFloat(AlbJavaCallFrame *frame, float value);
API void AlbJavaCallFrameSetResultDouble(AlbJavaCallFrame *frame, double value);
API void AlbJavaCallFrameSetResultObject(AlbJavaCallFrame *frame, void *value);

/* 读当前结果（on_leave 或 InvokeOriginal 之后读原方法结果用）。
 * bool/byte/char/short 用 Int（byte/short 按有符号扩展，char 按无符号，bool 0/1）；
 * OBJECT 返回全局引用（归引擎所有，不要 DeleteLocalRef/DeleteGlobalRef）。
 * frame 为空或当前方法返回类型与访问器不匹配时返回 0 / NULL。 */
API int AlbJavaCallFrameGetResultInt(AlbJavaCallFrame *frame);
API long long AlbJavaCallFrameGetResultLong(AlbJavaCallFrame *frame);
API float AlbJavaCallFrameGetResultFloat(AlbJavaCallFrame *frame);
API double AlbJavaCallFrameGetResultDouble(AlbJavaCallFrame *frame);
API void *AlbJavaCallFrameGetResultObject(AlbJavaCallFrame *frame);

/* 读当前待抛出的异常（jthrowable，全局引用，归引擎所有，不要删除；无异常返回 NULL）。 */
API void *AlbJavaCallFrameGetThrowable(AlbJavaCallFrame *frame);

/* 设置待抛出的异常（on_leave 里替换异常，或 on_enter 里跳过原方法但抛异常）。
 * 传 NULL 清除。 */
API void AlbJavaCallFrameSetThrowable(AlbJavaCallFrame *frame, void *throwable);

/* 主动执行原方法（不经过任何其它 hook 层）。0 = 成功；结果/异常同样落在 frame 上。
 * 只能在 on_enter 里调用；**自己调过之后请让 on_enter 返回 0**——返回非 0 会让框架
 * 再执行一次原方法（与 Java 侧 CallFrame.invokeOriginal + beforeCall 返回 true 同义）。 */
API int AlbJavaCallFrameInvokeOriginal(AlbJavaCallFrame *frame);


/* ===========================================================================
 * 主动调用 Java（CModule / native 插件）
 *
 * 上面那段是"Java 方法调过来"，这一段是反方向："C 主动调 Java"。框架负责
 * JNIEnv 的获取 / attach / detach，调用方不碰 env 生命周期：
 *
 *   static int job(void *env_, void *ud) {
 *     JNIEnv *env = (JNIEnv *) env_;
 *     jclass c = (jclass) AlbJavaFindClass(env, "com/foo/Bar");
 *     ...
 *   }
 *   int rc = AlbJavaCall(job, &my_ctx);
 *
 * 线程语义：
 *   - 已经是 Java 线程（当前线程已 attach）：直接给该线程的 env，**不 detach**；
 *     fn 里留下的 pending exception 原样保留（交给 Java 侧传播），只把返回码置为
 *     ALB_JAVA_CALL_ERR_THROW。
 *   - 非 Java 线程：AttachCurrentThreadAsDaemon（daemon 线程不会卡住 VM 关闭）→
 *     跑 fn → 清异常 → detach。无论 fn 怎么返回都会 detach。
 *
 * 异常：**detach 前必须清掉 pending exception**——ART 在 detach 时会把 pending
 * exception 交给 Thread.dispatchUncaughtException 跑未捕获异常处理器（通常是杀进程，
 * 且会调用 app 注册的 handler），所以框架在这里强制 clear 并用 ERR_THROW 把"抛过
 * 异常"报给调用方。
 *
 * **进入时已有 pending exception = 拒绝执行**（ALB_JAVA_CALL_ERR_PENDING）：JNI 在
 * pending 状态下不可靠——ART 对"抛出第二个异常"是直接 LOG(FATAL)
 *（Thread::ThrowNewException → AssertNoPendingExceptionForNewException），实测
 * pending 状态下调 AlbJavaFindClass 找一个不存在的类会让宿主进程 abort（A13 模拟器，
 * logcat: `thread.cc:2468 No pending exception expected: NumberFormatException`）。
 * 框架不替你清（那会吞掉你自己/上层 Java 帧的异常），只 fail-closed 并把控制权还给你。
 * 见 doc/pitfalls/pitfall-java-detach-pending-exception-20261116.md。
 *
 * 局部引用：框架用 PushLocalFrame/PopLocalFrame 包住 fn，**fn 里建的局部引用返回后
 * 全部失效**（跨调用持有请自己 NewGlobalRef/DeleteGlobalRef）；fn 里不要自己
 * push/pop 局部引用帧。全局引用本来就是调用方责任。
 *
 * 覆盖范围：**不要在 fn 里 longjmp 出去**——那会跳过 PopLocalFrame 与 detach，留下
 * 驻留 attach（daemon attach 不会卡住 VM 关闭，但该线程上的 env 会一直有效，后续
 * 行为就不可控了）。
 *
 * 两条辅助约定（按需使用，默认零开销）：
 *   - `AlbJavaCallEx(fn, user, &fn_result)`：框架状态（0 / ALB_JAVA_CALL_ERR_*）与
 *     "fn 自己返回了什么"分开拿——`AlbJavaCall` 在抛异常时只能用 ERR_THROW 覆盖 fn
 *     的返回值，想看 fn 的结果（或区分"抛了异常且我返回了 X"）就用 Ex。
 *   - `setprop debug.albatross.javacall 1`：每次 fn 抛异常时把异常类型 + 消息打到
 *     logcat（tag `albatross`）；默认关闭，只保留每进程一条不含细节的告警。异常被
 *     clear 之后它是拿不回来的，要现场就靠这个开关。
 *
 * 嵌套：内层 AlbJavaCall 会看到"已 attach"（GetEnv 命中），不会重复 attach/detach，
 * 所以把批量工作放进同一个 fn 里既省开销也最安全。非 Java 线程上每次调用都是一次
 * attach/detach（几十 µs 量级），不要放进每条事件的热路径。
 * =========================================================================== */

/* fn 的 env 参数类型是 void*：albatross.h 不依赖 jni.h（与 get_current_jniEnv /
 * AlbJavaCallFrameGetEnv 一致），脚本里一行 (JNIEnv *) 转换即可。 */
typedef int (*AlbJavaCallFn)(void *env, void *user_data);

enum {
  ALB_JAVA_CALL_OK = 0,
  ALB_JAVA_CALL_ERR_ARG = -1,     /* fn == NULL */
  ALB_JAVA_CALL_ERR_NO_VM = -2,   /* 进程里没有 JavaVM（非 Android / VM 未创建） */
  ALB_JAVA_CALL_ERR_ATTACH = -3,  /* AttachCurrentThreadAsDaemon 失败 */
  ALB_JAVA_CALL_ERR_FRAME = -4,   /* PushLocalFrame 失败（OOM，已 clear 异常） */
  ALB_JAVA_CALL_ERR_THROW = -5,   /* fn 里留下了 pending exception */
  /* 进入时线程上已有 pending exception（调用方自己没清）：fail-closed，fn 没跑、
   * 那个异常也没被吞。先把异常处理掉（Describe/Clear）再重调。 */
  ALB_JAVA_CALL_ERR_PENDING = -6,
  /* fork 出来的子进程（例如 cmodule_run_isolated）禁止调父进程遗留的 ART VM：
   * fail-closed，避免在子进程里卡死 ART 锁或崩。 */
  ALB_JAVA_CALL_ERR_FORKED = -7,
};

/* 在可用的 JNIEnv 上执行 fn。返回 fn 的返回值原样透传；框架自身的失败用
 * ALB_JAVA_CALL_ERR_*（-1..-4、-6、-7）；fn 抛过异常时返回 ALB_JAVA_CALL_ERR_THROW。
 * 因此 fn 不要用 -1..-7 表达业务结果（要分开"框架状态"和"fn 结果"用下面的 Ex）。 */
API int AlbJavaCall(AlbJavaCallFn fn, void *user_data);

/* 同上，但返回值只表示框架状态：ALB_JAVA_CALL_OK(0) / ALB_JAVA_CALL_ERR_*(负) /
 * ERR_THROW（fn 抛了异常）。fn 自己的返回值写进 fn_result（可为 NULL）——只在 fn
 * 真的执行过时才写（OK 与 ERR_THROW 都算执行过；参数错/无 VM/attach 失败/pending/
 * forked 时不动它）。 */
API int AlbJavaCallEx(AlbJavaCallFn fn, void *user_data, int *fn_result);

/* 按名解析类：加载器顺序与 Java 方法 hook 同一套（调用方 loader → FindClass →
 * 已缓存的 loader 列表 → 线程 context loader → app loader → 已加载类扫描），所以
 * 在非 Java 线程上也能拿到 app 自己的类与动态 dex 的类（裸 env->FindClass 只看 boot 类）。
 * name 接受 "a/b/C"、"a.b.C"、"La/b/C;" 以及数组描述符 "[Ljava/lang/String;" / "[I"。
 * 返回**局部引用**（随 AlbJavaCall 的局部帧 / detach 失效，别 DeleteGlobalRef），
 * 失败返回 NULL 且不留 pending exception。
 * env 必须是合法 JNIEnv*（通常在 AlbJavaCall 的 fn 里拿）；**env 上已有 pending
 * exception 时直接返回 NULL**（ART 在 pending 状态下抛第二个异常会 LOG(FATAL)，
 * 见上面的异常段——这里 fail-closed，异常留给调用方处理）。 */
API void *AlbJavaFindClass(void *env, const char *class_name);

/* 同 AlbJavaFindClass，但允许指定优先尝试的 ClassLoader（jobject，可为 NULL）。 */
API void *AlbJavaFindClassInLoader(void *env, const char *class_name, void *class_loader);

/* 把当前 env 上的 pending exception 格式化成可读文本（Throwable.toString()）写入 buf。
 * 返回写入字节数（不含 NUL；无 pending exception 返回 0 并置空串；参数非法返回 -1）。
 * **保留** pending exception（内部先取后 clear 再 Throw 回去），需要继续调 JNI 请
 * 调用方显式 (*env)->ExceptionClear(env)。 */
API int AlbJavaDescribeException(void *env, char *buf, int buf_size);


typedef enum {
  ALB_CPU_INVALID = 0,
  ALB_CPU_ARM = 1,
  ALB_CPU_ARM64 = 2,
  ALB_CPU_IA32 = 3,
  ALB_CPU_AMD64 = 4,
} AlbCpuType;

enum {
  ARG_INT = 'I',
  ARG_BOOL = 'Z',
  ARG_STR = 's',
  ARG_BYTE = 'B',
  ARG_LONG = 'J',
  ARG_VOID = 'V',
  ARG_JSON = 'j',
  ARG_SHORT = 'S',
  ARG_FLOAT = 'F',
  ARG_DOUBLE = 'D',
  ARG_CHAR = 'C',
  ARG_BYTES = 'b',
  ARG_PTR = 'p',
};
typedef char ArgType;


static inline AlbCpuType current_cpu_type() {
#if defined(__x86_64__)
  return ALB_CPU_AMD64;
#elif defined(__i386__)
  return ALB_CPU_IA32;
#elif defined(__aarch64__)
  return ALB_CPU_ARM64;
#elif defined(__arm__)
  return ALB_CPU_ARM;
#else
  return ALB_CPU_INVALID;
#endif
}

typedef enum AlbPageProtection {
  ALB_PAGE_NO_ACCESS = 0,
  ALB_PAGE_READ = (1 << 0),
  ALB_PAGE_WRITE = (1 << 1),
  ALB_PAGE_EXECUTE = (1 << 2),
  ALB_PAGE_SHARED = (1 << 3),
  ALB_PAGE_PRIVATE = (1 << 4),
} AlbPageProtection;
#define ALB_PAGE_RW ((AlbPageProtection) (ALB_PAGE_READ | ALB_PAGE_WRITE))
#define ALB_PAGE_RX ((AlbPageProtection) (ALB_PAGE_READ | ALB_PAGE_EXECUTE))
#define ALB_PAGE_RWX ((AlbPageProtection) (ALB_PAGE_READ | ALB_PAGE_WRITE | \
    ALB_PAGE_EXECUTE))

typedef struct WatchContext WatchContext;
typedef struct WatchHandler WatchHandler;
typedef enum AlbMemoryOperation {
  ALB_MEM_READ = 1,
  ALB_MEM_WRITE = 2,
  ALB_MEM_EXEC = 4,
} AlbMemoryOperation;

typedef struct {
  union {
    signed char v_i8;
    unsigned char v_u8;
    short v_i16;
    unsigned short v_u16;
    int v_i32;
    unsigned int v_u32;
#if __LP64__ || __arm__ || 1
    long long v_i64;
    unsigned long long v_u64;
    struct {
      unsigned int v1;
      unsigned int v2;
    } _u64;
#endif
    unsigned long v_world;
  };
  signed char size;
} MemoryVal;

typedef void (*WatchCallback)(WatchContext *, unsigned long address,
    AlbMemoryOperation operation, MemoryVal *v, void *userdata);

/* 监视 [address, address+size) 的读/写。传入带 TBI 标签的指针（bionic malloc
 * 在 arm64 上的默认形态）是受支持的（需 rwbp ≥0.4.27；旧模块见 AlbRwbpWatchType
 * 段的标签说明）：命中上报的地址统一是剥标签形态（与解释器后端一致）。 */
API WatchHandler *AlbatrossWatchMemory(void *address, unsigned long meme_size,
    void *userdata, AlbPageProtection access_mask, WatchCallback callback);

API void AlbatrossWatchRemove(WatchHandler **context);

/* ---- rwbp 内核读写断点（in-process 优先）----
 * 在**当前进程**里直接设点：一次 prctl 即可生效，不需要 RPC 往返，也不
 * 需要 root（目标与调用者同 uid/euid 即可）；跨进程/跨 uid 需要 root。
 * 内核侧实现见 kpms/rwbp。本族返回值约定：除 AlbRwbpWatchSupported()
 * （1/0）外，成功 >=0、失败 <0 且值即 -errno（裸 syscall 不设置 errno
 * 变量，勿写 "-errno" 转换——坑见 doc/pitfalls/pitfall-inline-syscall-errno-20261005.md）；
 * 模块未加载时 Supported()=0、其余接口返回负值（内核按未知 prctl 选项拒绝）。
 *
 * 读/写判据、调用点寄存器与事件序列都由内核侧给出，调用方不做指令模拟；
 * 限制见 kpms/rwbp/poc/README.md：普通断点在同页出现非命中访问后会把整页
 * 放开 5ms，窗口内的命中会静默丢失，热页上必须按尽力而为对待——**模块
 * ≥0.4.28 起这个盲窗有台账**（`AlbRwbpWatchStatusV2` + `AlbRwbpWatchStatsV2` 直读 win_opens/
 * win_open_now/win_ns/uaccess_opens + filtered_*）；≤0.4.27 无计数，只能用
 * 下面的盲区探针采样推断。
 *
 * 监视目标必须选**安静的数据页**：
 * - **arm 之前页必须已在页表里**：模块的 ADD 立刻保护该页，`mmap` 后没碰过的页
 *   （PTE 不存在）会返回 **-EFAULT(-14)**——目标自己先写一次该页，或让 ADD 前
 *   有一次真实访问；坑见 doc/pitfalls/pitfall-rwbp-watch-page-must-be-present-20261014.md；
 * - 不要指向代码页或与代码同页的缓冲（tcc cmodule 的 static 缓冲与代码同页）：
 *   保护代码页后取指即陷阱，目标线程会陷入内核态空转（2026-10-05 两台真机实测）；
 * - 启用了堆标签（TBI/scudo）的 app（Android 12+ 常见）上监视活动堆块后，
 *   free() 可能因指针标签在内核单步路径被清洗而 abort（"Pointer tag was
 *   truncated"）——这类目标改用 AlbatrossWatchMemory（页保护）或快照比对。
 * - **TBI 标签地址**：模块 ≥0.4.27 在用户地址边界做 untag 归一（与内核
 *   `untagged_addr()` 一致），带标签/剥标签的 addr 都能用，命中上报也是剥标签形态；
 *   模块 ≤0.4.26 的命中判据按原始 far/页**整值比较、不剥标签**，而目标代码用带标签
 *   堆指针访存时，规则（通常由框架按剥标签形态 arm）就会判不中 → `!matched_page`
 *   交回内核而页面 PTE_USER 已清 → 访存指令原地重试（**故障风暴**：线程 R 态自旋、
 *   SIGKILL 投不进、可拖重启设备），或静默丢事件（written=0）。旧模块下监视带标签
 *   堆指针务必先升级模块；坑见 doc/pitfalls/pitfall-rwbp-tbi-tagged-address-20261009.md。
 *
 * 事件通道是模块级单例环形缓冲（同时只能有一个 enable 者），由 enable 的
 * 一方独占读取；in-process 用法即"自己 enable、自己 drain"。
 *
 * 32 位（armv7/i686）用户态的兼容性：
 * - 模块与用户态之间是**定宽线协议**（include/rwbp.h 的 struct rwbp_trace_rec
 *   一律 424 字节、far@80 / regs@96 / pc@352），与指针宽度无关；旧头用
 *   `unsigned long` 曾在 ILP32 缩成 280 字节、把 far/pc/sp 全读成别的字段，
 *   坑见 doc/pitfalls/pitfall-rwbp-arm32-compat-no-far-20261027.md。
 * - 记录里的 sp/lr 来自 arm64 pt_regs，32 位目标那两格是 0：框架按 pstate.M[4]
 *   从 r13/r14 归一后再填进 `sp`/`lr`，`regs[]` 保持模块原值（AArch32 帧里
 *   regs[0..14] 就是 r0..r14）。
 * - 模块是否**服务 32 位任务**取决于模块版本/ROM：部分机型从 32 位进程调
 *   PR_RWBP_* 直接 -EINVAL（KP 的 prctl hook 只挂到原生 syscall 表），此时
 *   AlbRwbpWatchSupported() 返回 0，本组用例整体 skip——那不是 ABI 问题。
 */
typedef enum AlbRwbpWatchType {
  ALB_RWBP_READ = 1,
  ALB_RWBP_WRITE = 2,
  ALB_RWBP_RW = 3,
} AlbRwbpWatchType;

typedef struct AlbRwbpWatchEvent {
  unsigned long long seq;  /* 模块内单调递增，缺口即丢弃 */
  unsigned long far;       /* 触发访问的地址 */
  unsigned long pc;        /* 触发指令 */
  unsigned long lr;        /* 调用点（arm64=x30；32 位目标是 r14，框架已归一） */
  unsigned long sp;        /* arm64 为 sp；32 位目标是 r13，框架已归一 */
  unsigned long regs[31];  /* x0..x30，可反解访存宽度与写入值；v2 会话
                            * （EnableV2）另有 data[] 数据字节可直接取值。
                            * **32 位目标是 AArch32 兼容帧**：模块按 arm64 pt_regs
                            * 取槽位，故 regs[0..14] 存的是 r0..r14（LR=r14、
                            * SP=r13），regs[30] 恒 0；判断依据是 pstate.M[4]
                            * （bit4）——32 位帧置位、arm64 帧为 0。 */
  unsigned long rule_addr;
  unsigned int kind;       /* 0=命中 1=PC bypass 2=同页守卫 3=PAGE_OPEN(v2) */
  unsigned int is_write;
  unsigned int esr;
  unsigned int rule_len;
  int tid;
  int tgid;
} AlbRwbpWatchEvent;

/* 模块是否在位（1/0） */
API int AlbRwbpWatchSupported(void);

/* tid=0 表示当前线程所在进程；addr/size 为要监视的字节范围，type 见上 */
API int AlbRwbpWatchAdd(int tid, void *address, unsigned long size, int type);
API int AlbRwbpWatchDel(int tid, void *address);

/* 打开本进程（tgid）的事件通道；内部先停掉旧通道（含 Guard 采样）再使能，
 * 重复调用=重建环。ring_pages 为环大小（4KiB 页数），0 用模块默认（64 页；
 * 模块 ≤0.4.27 容量 704 条，≥0.4.28 按 424B 记录分配、容量 576 条，v1/v2
 * 会话同此——以返回值为准）。
 * 返回：**>=0 = 环可容纳的记录数（成功不是返回 0！）**；<0 = -errno。
 * 成功判据必须写 `ret >= 0`——写成 `ret == 0` 会把成功误判成失败
 * （2026-10-05 评估轮即因此把工作正常的模块判成"不可用"）。
 * Status 的返回值 >=0 = 当前可读条数（pending）；Drain/Stop 同样遵循上面的负值=-errno 约定。 */
API int AlbRwbpWatchEnable(unsigned int ring_pages);
/* 返回取到的事件数（<0 为 -errno）；max_events 为 events 数组容量 */
API int AlbRwbpWatchDrain(AlbRwbpWatchEvent *events, int max_events);
API int AlbRwbpWatchStatus(unsigned long *written, unsigned long *dropped, int *pid_filter);
API int AlbRwbpWatchStop(void);

/* ---- rwbp v2 事件通道（模块 ≥0.4.28；逐会话 opt-in）----
 * 用 AlbRwbpWatchEnableV2 打开的会话里，事件在 v1 字段之后追加：
 *   - time_mono_ns / time_real_ns：fault 时刻时间戳；模块缺 ktime 符号时恒 0，
 *     可用性看 AlbRwbpWatchStatusV2 填出的 ts_src 位掩码；
 *   - data[]/data_len/data_flags：数据字节快照。**读**事件=fault 时刻该地址处
 *     仍是访问前的内存；**写**事件=单步执行后的落地字节（data_flags 带
 *     ALB_RWBP_DATA_AFTER），stp/SIMD 等无法从寄存器重建的写也能直接拿到。
 *     注意 data_len 是"从 far 起页内连续可读的字节数"（上限 32），**不是访问
 *     宽度**——宽度仍要从指令/寄存器解；
 *   - 写事件的 data 是内核在单步后回填的：记录先以 dl=0 进入环，任何 drainer
 *     若抢在回填前把它取走，该记录就是 df=0/dl=0（"未捕获"，不会补发）。框架
 *     journal 的 drain 线程启动时先错开一拍再 drain（见
 *     doc/framework_feedback/bug-rwbp-journal-data-flake-nolibc-20261031.md），
 *     自建 drainer 请自行做同样的错峰；按 df/dl 过滤可识别这类记录；
 *   - kind 可能取 3=PAGE_OPEN：该页被放开的盲窗记录（带时间戳；EL1 uaccess
 *     放开的那条不带寄存器）。**它不是对监视地址的访问**，且 far 可能落在
 *     监视范围里（例如 write-only 监视下读该页任意字节都会记一条、far=被读
 *     地址）——消费者必须按 kind 过滤，只按地址范围过滤会冒出假命中；
 *     坑见 doc/pitfalls/pitfall-rwbp-v2-page-open-records-20261014.md。
 * 降级语义（模块 ≤0.4.27）：
 *   - EnableV2 请求了 v2 专属选项（flags / pc 过滤）→ -ENOTSUP；不带这些
 *     选项时自动退化为 v1 会话；
 *   - DrainV2 照常可用但 v2 尾全 0；StatusV2 的 v2 字段全 0（ts_src=0、
 *     rec_size=0）——据此判断"本次会话没有 v2 数据"。
 *   - **记录尺寸不符**（模块侧 rec_size != 本地 sizeof(struct rwbp_trace_rec)，
 *     未来 ABI 漂移）：drain 自动退回 v1 前缀语义（v2 尾巴全 0，与旧模块同）；
 *     StatusV2 仍如实报 rec_size/abi_version，据此能看出为什么没有尾巴。
 * 盲窗台账：只要模块 ≥0.4.28，StatusV2 的 win_opens/win_open_now/win_ns/
 * uaccess_opens 与 filtered_pid/filtered_pc 就有计数（v1 会话也有，计数与
 * v1/v2 无关）；≤0.4.27 全 0，只能靠上面的探针。注意这几个是**模块全局**计数：
 * 数的是"会话期间模块里任何一条规则的页"（别的 rwbp 使用者、框架自己的
 * modify 规则页都算），不区分 mm——要判"**你监视的那页**有没有被放开过"，
 * 用 v2 会话里的 kind=3 PAGE_OPEN 记录（in-process 的 pid_filter=tgid，天然
 * 只剩本进程的）。 */
typedef struct AlbRwbpWatchEventV2 {
  AlbRwbpWatchEvent v1;            /* v1 前缀（冻结布局，可直接 memcpy 出来） */
  unsigned long long time_mono_ns; /* CLOCK_MONOTONIC；ts_src 位 0 有效 */
  unsigned long long time_real_ns; /* CLOCK_REALTIME；ts_src 位 1 有效 */
  unsigned int data_len;           /* data[] 有效字节数；0=未捕获 */
  unsigned int data_flags;         /* ALB_RWBP_DATA_AFTER：写事件为单步后字节 */
  unsigned char data[32];          /* 自 far 起、页内裁剪，上限 32 字节 */
} AlbRwbpWatchEventV2;

#define ALB_RWBP_DATA_MAX   32u
#define ALB_RWBP_DATA_AFTER 1u  /* data[] 为指令执行后的内存 */
#define ALB_RWBP_FLAG_NO_DATA 1u /* 跳过每记录数据快照（省一次页表遍历） */
#define ALB_RWBP_TS_MONO    1u  /* time_mono_ns 有效 */
#define ALB_RWBP_TS_REAL    2u  /* time_real_ns 有效 */

typedef struct AlbRwbpWatchEnableOptions {
  unsigned int ring_pages; /* 0 用模块默认；含义同 AlbRwbpWatchEnable */
  unsigned int flags;      /* ALB_RWBP_FLAG_*（仅 v2 会话） */
  unsigned long pc_start;  /* PC 包含过滤 [start,end)；0/0=关闭（仅 v2） */
  unsigned long pc_end;
} AlbRwbpWatchEnableOptions;

typedef struct AlbRwbpWatchStatsV2 {
  unsigned long written;   /* 模块环：已记录条数 */
  unsigned long dropped;   /* 模块环：被覆盖丢弃（可见丢失） */
  unsigned long capacity;  /* 环容量（条） */
  unsigned long pending;   /* 当前可读条数 */
  int pid_filter;
  /* ---- v2（模块 ≤0.4.27 时全 0；台账字段 ≥0.4.28 恒有效） ---- */
  unsigned long rec_size;      /* 模块侧记录大小；与本地 sizeof 比对查 ABI 漂移 */
  unsigned long abi_version;   /* 模块 RWBP_VERSION_CODE */
  unsigned long ts_src;        /* ALB_RWBP_TS_* 位掩码；0=时间不可用 */
  unsigned long filtered_pid;  /* 被 pid_filter 拒掉的记录数 */
  unsigned long filtered_pc;   /* 被 PC 包含过滤拒掉的记录数 */
  /* 下面四行都是**模块全局**计数（会话期间模块里任何规则的页，不区分 mm）——
   * 只作信息透出；"你的页是否被放开"看 kind=3 PAGE_OPEN 记录。 */
  unsigned long win_opens;     /* 盲窗（grace 窗口）打开次数，按页计 */
  unsigned long win_open_now;  /* 当前仍放开的页数 */
  unsigned long long win_ns;   /* 已关闭盲窗的累计开放时长 */
  unsigned long uaccess_opens; /* EL1 uaccess 导致的放开（不会自动回保护） */
} AlbRwbpWatchStatsV2;

#if defined(__cplusplus)
static_assert(sizeof(AlbRwbpWatchEventV2) == sizeof(AlbRwbpWatchEvent) + 56,
    "AlbRwbpWatchEventV2 的 v2 尾大小与内核 rwbp_trace_rec tail(8+8+4+4+32) 漂移了");
#elif defined(__STDC_VERSION__) && __STDC_VERSION__ >= 201112L
_Static_assert(sizeof(AlbRwbpWatchEventV2) == sizeof(AlbRwbpWatchEvent) + 56,
    "AlbRwbpWatchEventV2 的 v2 尾大小与内核 rwbp_trace_rec tail(8+8+4+4+32) 漂移了");
#endif

/* 模块是否具备 v2 通道（≥0.4.28）：1/0。每次调用探测（1 次 prctl，**不缓存**：
 * 模块可被后装载或原地升级，缓存负结果会让本进程永远按 v1 走）。 */
API int AlbRwbpWatchSupportsV2(void);
/* v2 使能（options 可为 NULL=全默认）。返回值/错误约定同 AlbRwbpWatchEnable：
 * >=0=环容量、<0=-errno；旧模块 + v2 专属选项 = -ENOTSUP，无 v2 选项则退化
 * 为 v1 会话（成功）。 */
API int AlbRwbpWatchEnableV2(const AlbRwbpWatchEnableOptions *options);
/* 取 v2 事件（含 v1 前缀，字段用法同 AlbRwbpWatchDrain）。
 * 返回取到的事件数；max_events 为数组容量。 */
API int AlbRwbpWatchDrainV2(AlbRwbpWatchEventV2 *events, int max_events);
/* v2 状态（含盲窗台账）。out 不能为 NULL。返回 >=0 = 当前可读条数（pending）；
 * <0 = -errno（模块不在位为负）。模块 ≤0.4.27 时 v2 字段全 0。 */
API int AlbRwbpWatchStatusV2(AlbRwbpWatchStatsV2 *out);

/* ---- rwbp 事件 journal（文件落盘，agent 侧）----
 * 把 drain 循环 + NDJSON 落盘 + 周期台账写进框架：内部起一个线程，drain 到底、
 * 逐条写 NDJSON 事件行，并按 status_interval_ms 写 status 行。等价于 doubao 侧
 * prybar 探针的 journal 逻辑（字段名与之对齐，宿主机工具可直接复用）。
 *
 * 单会话语义：与 AlbRwbpWatchGuardStartSampling / AlbRwbpWatchProbe 互斥（同一
 * 时刻只允许一个 drainer；Start 会先停掉 Guard 采样，与 Enable 的既有行为一致；
 * journal 期间 Probe 返回 -EBUSY）。Stop 只停 journal 线程并补一次末次排空，
 * **不释放会话/事件环**——释放仍走 AlbRwbpWatchStop（它也会顺带停 journal）。
 *
 * NDJSON 行：
 *   事件行 {"t":<ms>,"seq":...,"kind":...,"w":0/1,"far":"0x..","pc":"0x..",
 *           "lr":"0x..","sp":"0x..","tid":...,"ra":"0x..","rl":...,"r":[x0..x30]
 *           [,"t_ns":...,"t_real":...,"df":...,"dl":...,"data":"<hex>"]}
 *     （方括号内为 v2 会话（模块 ≥0.4.28）才有的尾部字段；t 为落盘点
 *      CLOCK_MONOTONIC ms，t_ns 为内核 fault 记录时刻，同钟可直接互减）
 *   status 行 {"t":<ms>,"status":1,"written":...,"dropped":...,"pending":...,
 *             "capacity":...,"lines":...,[v2 台账: "filtered_pc"/"filtered_pid"/
 *             "win_opens"/"win_open_now"/"win_ns"/"uaccess_opens"]}
 */
enum {
  /* v2：跳过每记录数据快照（省一次页表遍历；仅 v2 会话） */
  ALB_RWBP_JOURNAL_F_NO_DATA = 0x1,
  /* 模块不支持 v2（<0.4.28）时直接失败（-ENOTSUP），不退化成 v1 会话 */
  ALB_RWBP_JOURNAL_F_REQUIRE_V2 = 0x2,
};

typedef struct AlbRwbpWatchJournalOptions {
  const char *path;           /* NDJSON 输出路径（必填；覆盖写，Start 时打开） */
  unsigned int ring_pages;    /* 0 = 模块默认 */
  unsigned int flags;         /* ALB_RWBP_JOURNAL_F_* */
  unsigned long pc_start;     /* PC 包含过滤 [start,end)（仅 v2；0,0 = 关） */
  unsigned long pc_end;
  int status_interval_ms;     /* status 行间隔；<=0 取默认 2000ms */
} AlbRwbpWatchJournalOptions;

typedef struct AlbRwbpWatchJournalStats {
  unsigned long long lines;       /* 已写行数（事件行 + status 行） */
  unsigned long long events;      /* 其中事件行数 */
  unsigned long long bytes;       /* 已写字节数（行长度累加，近似） */
  unsigned long long dropped;     /* 末次 status 读到的环内丢弃 */
  unsigned long long filtered_pc; /* 末次 status 读到的 v2 PC 过滤计数（v1/旧模块恒 0） */
  unsigned long long win_opens;   /* 末次 status 读到的 v2 盲窗打开计数 */
  int v2;                         /* 本会话是否 v2 */
  int running;                    /* journal 线程是否在跑 */
} AlbRwbpWatchJournalStats;

/* 启动 journal。返回 >=0 = 事件环容量；<0 = -(errno)（-EINVAL 参数非法，
 * -EBUSY 已有 journal 在跑，-ENOTSUP REQUIRE_V2 但模块旧，其余为 enable 错误）。
 * 打开文件失败时不触碰会话；enable 失败按 AlbRwbpWatchEnableV2 语义处理
 * （通道会被停掉，旧会话不恢复）。 */
API int AlbRwbpWatchJournalStart(const AlbRwbpWatchJournalOptions *options);
/* 停线程 + 末次排空；返回 1 = 停了，0 = 本来没跑。会话/事件环不释放。 */
API int AlbRwbpWatchJournalStop(void);
/* 读统计（out 不能为 NULL）。返回 0；未运行时字段清零、running=0。 */
API int AlbRwbpWatchJournalStatus(AlbRwbpWatchJournalStats *out);

/* 盲区探针：把 address 处 size 字节**原样写回**一次（no-op 写，只由本进程线程
 * 执行），再把通道里已就绪的事件取到 events（等价一次 drain，调用方照常处理，
 * 计入 drained_out）。判定：
 *   1 = 捕获到本次探针的写事件 → 页面当时受保护，投递正常；
 *   0 = 未捕获 → 页面当时处于 grace 盲区（该会话可能漏事件，热页必须按此判据
 *       采样并告警）；
 *  <0 = -errno。
 * 原理：探针访问走目标进程自己的页表，页面受保护时必然触发断点；模块在
 * fault 路径里就写记录，所以"没事件"就等于"这次访问没被陷阱"。
 * 注意：会消费事件（请把取到的照常处理）；wait_ms 用于在 grace 窗口内等待，
 * 期间会推进时间使过期的页面重新受保护。 */
API int AlbRwbpWatchProbe(void *address, unsigned long size, int wait_ms,
    AlbRwbpWatchEvent *events, int max_events, int *drained_out);

/* 探针采样统计 + 阈值告警。
 * 不额外起线程：调用方按自己的节奏（例如每次 drain 之后、或每秒一次）调用
 * AlbRwbpWatchProbe，这里只做累计与判定；连续判盲达到阈值即把该会话标记为
 * 不可信（reliable=0），据此在结果里给出告警，避免把"静默丢事件"当成
 * "没人访问过这个字段"。 */
#define ALB_RWBP_GUARD_DEFAULT_MISS 3

typedef struct AlbRwbpWatchGuardStats {
  unsigned long probes;             /* 采样次数 */
  unsigned long blind;              /* 判盲次数 */
  unsigned long consecutive_blind;  /* 最近连续判盲次数 */
  int miss_threshold;               /* 连续多少次判盲视为不可信 */
  int reliable;                     /* 1=至今未超阈值；0=会话不可信 */
} AlbRwbpWatchGuardStats;

/* 重置统计并设定阈值（miss_threshold<=0 用默认值） */
API void AlbRwbpWatchGuardReset(int miss_threshold);
API void AlbRwbpWatchGuardGet(AlbRwbpWatchGuardStats *out);

/* 定时采样（agent 侧用）：内部起一个线程，每 interval_ms 探针一次（自己 drain，
 * 事件转存内部缓冲），调用方照常用 AlbRwbpWatchDrain 取事件——采样期间由采样
 * 线程独占 drain，手动的 AlbRwbpWatchProbe 会返回 -EBUSY。
 * interval_ms<=0 取默认 100ms。返回 0 或 -errno。 */
API int AlbRwbpWatchGuardStartSampling(void *address, unsigned long size, int interval_ms);
API int AlbRwbpWatchGuardStopSampling(void);

API int AlbatrossRegisterRpcServer(void *server, void *address, const ArgType *args, unsigned char argCount,
    ArgType ret, const char *callName, int overwrite);

/* 取当前进程的默认 RPC server(注入进目标进程时即注入侧那个 server)。
 * 只有注入进程里有, 其它场景(宿主程序、根服务进程)返回 NULL。
 * 用途: 让拿不到宿主 entry 参数 server 的代码(CModule 脚本、hook 回调)也能
 * 注册自己的 RPC 方法: AlbatrossRegisterRpcServer(AlbatrossGetRpcServer(), ...)。 */
API void *AlbatrossGetRpcServer(void);

/* CModule: 进程内 tcc 动态编译 C 源码(类似 frida CModule)。
 * 编译出的代码可直接调用本头文件的全部 API 与常见 libc 函数。 */
typedef struct AlbCModule AlbCModule;

/* 编译 C 源码。options 为附加 tcc 选项(如 "-DFOO=1"), 传 NULL 即默认;
 * symbol_names/symbol_addrs 为注入的外部符号(源码里 extern 声明直接引用),
 * 可为空; 失败返回 NULL 并把错误文本(截断)写入 error。
 * 编译缓存: 相同 (源码, 选项, 注入符号表) 返回同一共享句柄(引用计数),
 * 每次成功编译都要对应一次 Free。
 * 生命周期回调(可选, 对齐 frida CModule 的 init/finalize, 都是"按模块一次"):
 * 源码定义 int alb_module_init(void) 则在重定位成功后、本函数返回前调用,
 * 返回非 0 判加载失败(返回 NULL, error 带返回码, 模块销毁);
 * 源码定义 void alb_module_fini(void) 则在最后一个引用释放、代码页销毁前
 * 调用一次(init 失败的销毁路径也会调, 用于回收 init 的半成品)。
 * 注意: 两个回调都在编译锁内执行, 回调里不得再编译/释放模块(非递归锁, 自死锁)。 */
API AlbCModule *AlbatrossCompileCModule(const char *source, const char *options,
    const char **symbol_names, void **symbol_addrs, int symbol_count,
    char *error, int error_size);

/* 取 CModule 内定义的符号(函数或全局变量)地址, 不存在返回 NULL。
 * 注意: 释放模块前必须先卸载 C 侧安装的 hook(或让脚本用 alb_module_fini
 * 在卸载回调里自行清理, 见 AlbatrossCompileCModule)。 */
API void *AlbatrossCModuleGetSymbol(AlbCModule *module, const char *name);

/* 释放一次 CModule 引用; 缓存共享模块在最后一个引用释放时才 tcc_delete。
 * 最后一个引用释放时会做一次引用审计(AlbatrossCModuleAudit): 若代码页里
 * 仍有被引用的 hook 回调 / 延迟 hook / 已注册 RPC, 会经 AlbLog 打出告警
 * (不阻止释放也不自动卸载, 残留引用随后即悬空)。 */
API void AlbatrossCModuleFree(AlbCModule *module);

/* ---- CModule 自省 / 调试(便于 AI/工具离线归因, 见 skill runtime-rpc.md) ---- */

/* 模块台账文本: 头部一行(cmodule#id handle=0x.. src=哈希 refs=.. cached=..
 * note=".." range=..)+ 代码页区间 + 导出符号表(name +0x偏移); 尾部在存在
 * 残留引用时附 audit 明细。写不下会截断(总长可远大于 1KB, 传足量缓冲)。
 * 返回写入的字节数(不含结尾 NUL); 缓冲不足时返回需要的长度。 */
API int AlbatrossCModuleDescribe(AlbCModule *module, char *out, int out_size);

/* 存活模块清单: 最多填 max 个句柄进 out(max<=0 表示只数不填), 返回存活模块
 * 总数(可能大于 max)。用于跨会话盘点"进程里现在有哪些脚本"。
 * 注意: 句柄的生存期由调用方负责(拿到后别跨线程/跨时刻直接 Describe——
 * 要"一次拿全量台账"用 AlbatrossCModuleDescribeAll)。 */
API int AlbatrossCModuleList(AlbCModule **out, int max);

/* 全部存活模块的台账(每模块一行头部, 与 AlbatrossCModuleDescribe 首行同格式),
 * 单次持锁完成——避免"List 拿句柄 → 逐个 Describe"之间模块被并发释放。 */
API int AlbatrossCModuleDescribeAll(char *out, int out_size);

/* 模块源码副本(编译时保存; 释放前有效), 无源码返回 NULL。 */
API const char *AlbatrossCModuleGetSource(AlbCModule *module);

/* 导出符号表文本("name +0xoffset" 每行一个); 返回写入字节数。 */
API int AlbatrossCModuleGetSymbols(AlbCModule *module, char *out, int out_size);

/* 内置能力清单文本: 构建模式/入口约定/虚拟头清单/框架 API 名/内置 libc 名。
 * 供脚本与工具查询"哪些符号可以直接用", 不用猜。返回写入字节数。 */
API int AlbatrossCModuleGetCapabilities(char *out, int out_size);

/* 模块备注(属主/用途), 用于多会话/多 agent 并发时互相识别; NULL 清除。 */
API void AlbatrossCModuleSetNote(AlbCModule *module, const char *note);
API const char *AlbatrossCModuleGetNote(AlbCModule *module);

/* 地址 -> "cmodule#id 符号+0x偏移" 文本(addr 落在某个存活模块的代码页区间内
 * 时)。tombstone/backtrace 里的 PC 可以拿它离线归因到脚本符号。
 * 返回 1 = 命中(文本已写), 0 = 不在任何模块内。 */
API int AlbatrossCModuleSymbolize(void *addr, char *out, int out_size);

/* 引用审计: 检查模块代码页内的地址是否仍被 hook 回调 / 延迟 hook / 已注册
 * RPC 方法引用, 返回位掩码(见 ALB_CMODULE_REF_*), 明细文本(可空)写 out。 */
#define ALB_CMODULE_REF_HOOK 1u       /* 替换式/插桩式 hook 的回调或 listener */
#define ALB_CMODULE_REF_DELAYED 2u    /* 延迟 hook(按库/偏移)条目的回调 */
#define ALB_CMODULE_REF_RPC 4u        /* 脚本经 AlbatrossRegisterRpcServer 注册的方法 */
#define ALB_CMODULE_REF_JAVA_HOOK 8u  /* 脚本经 AlbJavaHook* 安装的 Java 方法 C 回调 */
API unsigned AlbatrossCModuleAudit(AlbCModule *module, char *out, int out_size);

/* 合作式取消/超时: 脚本在长循环里调用(无参数, 自动按返回地址归属到当前模块)。
 * 返回 0 = 继续跑; 1 = 该模块已被 AlbatrossCModuleCancel; 2 = 超过
 * AlbatrossCModuleSetDeadline 设定的死线。脚本应按返回值尽快退出(检查点式,
 * 框架不强制打断)。不在任何模块代码内调用返回 0。 */
API int AlbatrossCModuleCheckpoint(void);
API void AlbatrossCModuleCancel(AlbCModule *module);
/* ms_from_now <= 0 清除死线; 死线用单调钟, 进程内所有模块独立。 */
API void AlbatrossCModuleSetDeadline(AlbCModule *module, long ms_from_now);

/* 通用调用(供 RPC/宿主用): 按 argv 形态入口约定调用模块导出函数
 *   long entry(const unsigned long *argv, int argc, char *out, int out_size)
 * 约定: 传给入口的 out_size 是"可用字符数"(本函数传 out_size-1, 末尾由框架补
 * NUL) —— 脚本按 snprintf(out, out_size, ...) 写即可; out 传 NULL 时按 0 传。
 * 返回入口的机器字返回值; 入口不存在返回 -1(err 写原因)。
 * 与 cmodule_call_v 同语义(见 skill runtime-rpc.md)。 */
API long AlbatrossCModuleCall(AlbCModule *module, const char *entry,
    const unsigned long *argv, int argc, char *out, int out_size,
    char *error, int error_size);

/* 受守卫调用(供 RPC/宿主用): 按字符串入口约定调用模块导出函数
 *   usize entry(const char *arg, char *out, int out_size)
 * 入口约定与 cmodule_run/cmodule_call 一致(out_size 传"可用字符数", 末尾由
 * 框架补 NUL); 返回入口的机器字返回值, 入口不存在或脚本被守卫拦下时返回 -1
 * 并把原因写进 error。
 * "守卫"= 进程内故障兜底(与 AlbatrossCModuleSetRunTimeout 同一套机制): 脚本
 * 在调用期间触发 SIGSEGV/SIGBUS/SIGILL/SIGFPE/SIGABRT 时, 框架把它转成 error
 * 文本(信号名/故障地址/PC 符号化/寄存器快照)并返回 -1, 进程不崩 —— best-effort,
 * 边界语义见 doc/pitfalls/pitfall-cmodule-guard-longjmp-20261014.md。 */
API long AlbatrossCModuleInvoke(AlbCModule *module, const char *entry, const char *arg,
    char *out, int out_size, char *error, int error_size);

/* 非合作式运行超时(毫秒, <=0 关闭): 对该模块**之后每次调用**生效。到点时由
 * 看门狗线程给被守卫线程递一个进程内信号, 守卫把这次调用按"运行超时"中断并
 * 返回错误(脚本不必自己调 Checkpoint)。与合作式的 AlbatrossCModuleSetDeadline
 * 互补: 死线要求脚本在长循环里主动查询, 本超时由框架强制打断(best-effort:
 * 跳出点可能在任意指令上, 跳出后模块标记 faulted 并从编译缓存剔除, 建议重新
 * 编译再跑)。cmodule_run / cmodule_run_isolated 由 RPC 侧默认设置(cmodule_run
 * 默认 30s), cmodule_call/cmodule_call_v 默认不设, 需要时经 cmodule_set_timeout
 * 或本 API 打开。 */
API void AlbatrossCModuleSetRunTimeout(AlbCModule *module, long ms);

/* 隔离执行(一次性脚本的"试跑"通道): fork 一个子进程, 在子进程里执行
 * alb_module_init(若有) -> entry(默认 alb_main) -> alb_module_fini(若有),
 * 父进程等它结束(带 timeout_ms 超时, 到点 SIGKILL 收尸)。
 *   - 脚本崩溃: 父进程不受影响, 返回 -1, error 带信号名/故障地址/PC 符号化;
 *   - 脚本死循环: 到时杀掉子进程, *timed_out 回填 1;
 *   - 副作用隔离: 脚本对内存的写入只落在子进程副本(模块代码页若为 memfd 共享
 *     映射, 也已在子进程内私有化), 父进程状态不变 —— 正因为如此, **装 hook /
 *     改目标内存这类脚本在隔离模式里不会对父进程生效**: 验证逻辑与查内存用隔离,
 *     要改状态用 AlbatrossCompileCModule + AlbatrossCModuleInvoke。
 * 父进程侧编译(编译缓存生效, 但不跑 init); 返回值 = 入口的机器字返回值, 失败
 * (编译失败/入口缺失/崩溃/超时)返回 -1。*run_ms 回填子进程实际运行毫秒,
 * *term_signal 回填死亡信号(0 = 正常退出), *timed_out 回填是否超时被杀; 三个
 * 出参都可传 NULL。timeout_ms <= 0 用默认值(30s)。
 * 约束: 子进程里脚本只应做"读/算"——父进程其它线程持有的锁不在子进程里复现,
 * 调框架 API 可能等锁到超时; fork 瞬间父进程其它线程持有分配器锁的极小窗口内
 * 子进程可能卡住, 表现为 timed_out 而非脚本问题, 重试即可。 */
API long AlbatrossCModuleRunIsolated(const char *source, const char *options,
    const char *entry, const char *arg, long timeout_ms,
    char *out, int out_size, char *error, int error_size,
    long *run_ms, int *term_signal, int *timed_out);

/* 编译自检(预检通道, 不注入目标进程也能查): fork 子进程拿 tcc 真编译
 * (compile + relocate), 不跑 alb_module_init、不入编译缓存 —— 只回答"这份
 * 源码能否编译通过"。编译器自身被病态输入打崩时只死子进程, 本进程不受影响。
 * 返回 1 = 编译+重定位成功; 0 = 失败, error 带带行号的 tcc 错误文本(末尾附
 * [hint])、编译器崩溃或超时说明。timeout_ms <= 0 用默认值(30s)。
 * 相对目标进程内编译的语义差异(根服务预检场景):
 *   - 符号面 = 内置两张表(albatross_symbols/libc_symbols); nolibc 构建无
 *     dlsym 兜底, 只靠 dlsym 才能解析的符号在这里判"未定义"(宁严勿松);
 *   - 注入符号表不参与, 引用注入符号(symbols 参数)的脚本在这里报 unresolved;
 *   - 不跑 init, init 的运行期问题(装钩失败等)不在覆盖范围。
 * 32 位目标脚本在 64 位根服务上指针宽度不同, 请配合主机侧 cmodule_lint.py
 * --arch arm/i386 或目标进程内 cmodule_compile 验证。 */
API int AlbatrossCModuleCompileCheck(const char *source, const char *options,
    long timeout_ms, char *error, int error_size);

/* 内存区间可读/可写探测(免 ptrace)。
 * 整个 [address, address+size) 都满足权限才返回 1; 0 = 不可用/越界/参数非法。
 * 判定按"区间被满足权限的映射连续覆盖": 跨相邻同权限映射也算通过(不要求落在
 * 同一个映射内)。
 * 可读: 先走 process_vm_readv(读自身)逐页认证(一次系统调用, 页权限为准);
 *   区间超过 64 页或系统调用不可用时退回 /proc/self/maps。
 * 可写: 只有 /proc/self/maps 一条路 —— 没有"只验证不落笔"的写类系统调用
 *   (msync 各 flag/mincore/madvise 只证明已映射, 对 PROT_NONE/只读同样成功;
 *   process_vm_writev 非零长度即真写数据, 零长度 iovec 不做任何验证)。
 * 用途: 脚本对算出来的地址先验后用(装钩/读写内存前自检), 见 skill 的脚本模板。 */
API int AlbMemoryReadable(void *address, unsigned long size);
API int AlbMemoryWritable(void *address, unsigned long size);

/* 自检式内存读写(免 ptrace, 对自身地址空间): 走 process_vm_readv/writev 读/写
 * 本进程内存, **地址非法时返回 -1 而不是 SIGSEGV 崩进程** —— 脚本拿算出来的
 * 地址盲读写时, 用这两个函数代替裸指针解引用。
 * 成功返回读/写的字节数(等于 size), 失败返回 -1。对自身读写免 ptrace 权限;
 * 只读页写、未映射页读写都会失败返回(内核 EFAULT), 不会触碰目标内存。
 * 约束: **每次调用一次 process_vm_readv 系统调用**(arm64 真机实测: 64B ≈ 3.0µs,
 * 4KB ≈ 19µs), 只适合探针/补丁这类低频访问; 采样循环/热路径用下面的
 * AlbMemoryWindow(裸读, 4KB ≈ 0.6µs)或裸指针(先 AlbMemoryReadable 验后用)。
 * 与 process_vm_readv/writev 的关系: 这两个是它的别名封装(免构造 iovec)。 */
API long AlbMemoryRead(void *address, void *buffer, unsigned long size);
API long AlbMemoryWrite(void *address, const void *buffer, unsigned long size);

/*
 * ---- 已验证区间的热路径读取(轮询采样器 / 变化检测) ----
 *
 * AlbMemoryRead 每次都是一次系统调用(见上)。VMP 热页取证、VM 状态采样这类
 * "每秒几千到几万次读同一段内存"的场景用它等于自杀, 但这个窗口把"验证"和
 * "读"拆开:
 *
 *   AlbMemoryWindowOpen(addr, size)      一次完整可读性验证(逐页 1 字节探针,
 *                                        ≤64 页一次系统调用; 更大回落 maps)
 *   AlbMemoryWindowValidate(w)           重新验证 —— **每个采样 tick 调一次**
 *                                        (≈一次系统调用), 失败后窗口转失效态
 *   AlbMemoryWindowRead(w, off, buf, n)  **裸 memcpy, 无系统调用**(4KB≈0.6µs)
 *   AlbMemoryWindowClose(w)
 *
 * 契约:
 *  - Read 只在窗口有效时读; Validate 失败后 Read 直接返回 -1 **不碰内存**
 *    (不会把进程带走)。但 **Validate 只能把风险压到大概率安全, 不能消除
 *    TOCTOU**: Validate 返回 1 之后、Read 的裸 memcpy 落地之前, 目标区间仍可能
 *    被 munmap/mprotect 掉 —— 裸读直接 SIGSEGV 把进程带走。"每次 Read 前都
 *    Validate"与"每个 tick 一次"面对这个窗口同样无能为力(Validate 本身也是
 *    先于 Read 完成的), 不要把它当成安全保证。真正安全的用法只有:
 *    只对**自己保证不会被 unmap** 的区间开窗口(本模块/框架的代码与静态数据,
 *    且模块不 dlclose); 会消失的区间(目标随时 free/munmap 的堆、文件映射)
 *    改用 AlbMemoryRead(process_vm_readv, 地址非法返回 -1 而不是崩)。
 *  - 越界(offset+n > size)、size==0、窗口为 NULL 都返回 -1; Open 失败返回 NULL。
 *  - 窗口不持有映射、不阻止 munmap, 只缓存"上次验证结论"; 目标区间长寿
 *    (加载库的代码段/全局结构)时可以只在 Open 时验证一次 —— 前提仍是上一条
 *    的"自己保证不 unmap", 长寿只是降低概率, 不是安全边界。
 *  - 一致性: 目标在改这段内存时, 单次 Read 可能读到撕裂的中间态。要一致快照就
 *    读两遍比对(见 skill 的采样器模板), 框架不代做。
 */
typedef struct AlbMemoryWindow AlbMemoryWindow;

API AlbMemoryWindow *AlbMemoryWindowOpen(void *address, unsigned long size);
API int AlbMemoryWindowValidate(AlbMemoryWindow *window);
API long AlbMemoryWindowRead(AlbMemoryWindow *window, unsigned long offset,
    void *buffer, unsigned long size);
API void AlbMemoryWindowClose(AlbMemoryWindow *window);


/*
 * Stalker: 动态代码追踪 (指令级重编译插桩)。对齐 frida 的 Stalker 模型:
 * 一个 tracker 句柄 + 可选的 transformer (改写被翻译的指令) + 可选的
 * event sink (接收执行事件)。
 *
 * 典型用法(从 CModule 或宿主 C 代码):
 *
 *   static volatile int g_execs;
 *   static void on_event(const AlbStalkerEvent *e, void *ud) {
 *     if (e->type == ALB_STALKER_EVENT_EXEC) g_execs++;
 *   }
 *   AlbStalkerHandle *s = AlbStalkerNew();
 *   AlbStalkerExcludeNamed(s, "jit-code-cache");   // 裸 follow 必做
 *   AlbStalkerEventSinkHandle *sink = AlbStalkerEventSinkNew(ALB_STALKER_EVENT_EXEC, on_event, 0);
 *   AlbStalkerFollowCurrentThread(s, 0, sink);      // 调用点之后的代码进入追踪
 *   ...被追踪的代码...
 *   AlbStalkerUnfollowCurrentThread(s);
 *   AlbStalkerEventSinkFree(sink);
 *   AlbStalkerFree(s);
 *
 * 约束(与 Java 暴露层一致):
 *  - 事件 / transformer / callout 回调都在被追踪线程同步执行, 除读写事件或
 *    寄存器外不要做重活, 也不要在回调里调用 stalker API。
 *  - 裸 follow 必须先 Exclude JIT 代码缓存(见上方示例): 其内容被运行时
 *    持续失效与地址复用, 翻译后重写执行必然崩溃。
 *  - 先 Unfollow 再 Free 句柄; FollowFunction 挂的 hook 要先
 *    AlbStalkerUnfollowFunction 卸载; CModule 里定义的回调函数在
 *    AlbatrossCModuleFree 后失效, 必须先结束追踪。
 *  - 编译路径假定不重入 libc 分配器: 跟踪范围建议用 Exclude/Include
 *    限定在目标代码内, 不要裸 follow 整个进程。
 *  - 被追踪代码抛 C++ 异常: x86_64 (host/Android) 与 arm64 上已支持异常穿过
 *    插桩帧(展开前预改写排除调用的代码板返回点、FollowFunction 拦截器的
 *    leave 陷阱), 依赖 __cxa_throw / _Unwind_RaiseException /
 *    __gxx_personality_v0 钩子(首个 AlbStalkerNew 安装, ALB_STALKER_UNWIND=0
 *    关)。arm64 上 **pac-ret**(`-mbranch-protection=pac-ret`)的签名返回地址帧
 *    同样支持: 去签名用 XPACLRI(按硬件 VA 位宽, 不认证), 改写后的槽按同键
 *    (CIE 的 'B' 位) + 同 modifier(该帧 CFA)重签; sign(cfa, 去签名值) 与槽里
 *    原值逐位不符时不改写(行为回到 terminate, 不会写坏栈)。
 *    限制: 不要把 C++ 运行时(libstdc++/libc++)用 ExcludeModule 排除出插桩范围;
 *    非标准 modifier 的签名帧(自写汇编)、DW_CFA_*expression 帧、
 *    _Unwind_ForcedUnwind、throw; 重抛(Android)、nolibc/32 位/arm32 不支持
 *    (行为与未支持前一致: terminate)。
 *  - 被追踪代码 longjmp: libc + LP64 的 x86_64/arm64 上已支持(首个
 *    AlbStalkerNew 安装 setjmp/longjmp 家族钩子, ALB_STALKER_LONGJMP=0 关)。
 *    跳回**本会话代码板续段**时恢复记账后继续插桩; 跳出追踪范围时结束本次
 *    会话(ctx 池化/回收, 落地代码原生执行) —— 不再把落地函数拖进 trace, 也
 *    不会让 pending_calls 失衡卡死 ctx。附带效果: setjmp/longjmp 入口被自动
 *    追加进本句柄的排除表(调用边界按排除调用原生执行)。nolibc/32 位/arm32
 *    仍是旧行为(不支持)。
 */
typedef struct AlbStalkerHandle AlbStalkerHandle;
typedef struct AlbStalkerTransformerHandle AlbStalkerTransformerHandle;
typedef struct AlbStalkerEventSinkHandle AlbStalkerEventSinkHandle;
/* transformer 回调内传给用户的迭代器句柄 */
typedef struct AlbStalkerIteratorHandle AlbStalkerIteratorHandle;
/* callout 回调内传给用户的寄存器现场句柄 */
typedef struct AlbStalkerContextHandle AlbStalkerContextHandle;

/* 事件掩码, 与内部事件类型一一对应 */
enum {
  ALB_STALKER_EVENT_CALL = 1 << 0,
  ALB_STALKER_EVENT_RET = 1 << 1,
  ALB_STALKER_EVENT_EXEC = 1 << 2,
  ALB_STALKER_EVENT_BLOCK = 1 << 3,
  ALB_STALKER_EVENT_COMPILE = 1 << 4,
};

/* 事件, 布局与内部 AlbEvent 一致 */
typedef struct AlbStalkerEvent {
  unsigned int type;
  union {
    struct {
      unsigned long location;
      unsigned long target;
      unsigned int depth;
    } call;
    struct {
      unsigned long location;
      unsigned long target;
      unsigned int depth;
    } ret;
    struct {
      unsigned long location;
      /* 块编译期算出的本指令读/写 GPR 掩码(位=槽位, 与
       * AlbStalkerIteratorRegMask 同序); 值要在事件回调的 cpu_context 里按槽位
       * 自取, 不需要寄存器可忽略。槽位序(架构固定):
       *   arm64: 0-28=x0-x28, 29=fp(x29), 30=lr(x30), 31=sp
       *   arm  : 0-15 = r0-r15
       *   x64  : rax,rcx,rdx,rbx,rsp,rbp,rsi,rdi,r8,r9,r10,r11,r12,r13,r14,r15
       *   x86  : eax,ecx,edx,ebx,esp,ebp,esi,edi
       * 只能追加在 location 之后(与内部 AlbExecEvent 布局互锁) */
      unsigned int regs;
    } exec;
    struct {
      unsigned long start;
      unsigned long end;
    } block;
    struct {
      unsigned long start;
      unsigned long end;
    } compile;
  };
} AlbStalkerEvent;

/* 迭代器回吐的指令信息(id 为架构相关 opcode: X86_INS_* / ARM64_INS_* 等) */
typedef struct AlbStalkerInstruction {
  unsigned long address;
  unsigned int size;
  unsigned int id;
} AlbStalkerInstruction;

/*
 * transformer 回调: 逐条遍历被翻译块里的指令, 对每条指令调用
 * AlbStalkerIteratorKeep 保留, 不 keep 即跳过(如筛除某个 call)。
 * 遍历结束由框架隐式处理, 用户不必也无需调用 next 到返回 0 之外的操作。
 */
typedef void (*AlbStalkerTransformFunc)(AlbStalkerIteratorHandle *iterator,
    void *user_data);

/* callout 回调: 在指定指令执行前插入的 C 回调, 可读写寄存器 */
typedef void (*AlbStalkerCalloutFunc)(AlbStalkerContextHandle *context,
    void *user_data);

/* 事件回调: 在被追踪线程同步调用 */
typedef void (*AlbStalkerEventFunc)(const AlbStalkerEvent *event,
    void *user_data);

/* 生命周期: 有活动会话、或还有未卸载的 FollowFunction hook 时 Free 返回非 0
 * 并保持句柄有效(后者先 AlbStalkerUnfollowFunction)。
 * Free 会先阻止新的句柄 API 调用进入并等待在途调用完成(最多约 5s, 超时同样
 * 返回 -1)。生命周期门覆盖: FollowThread/UnfollowThread、FollowFunction/
 * UnfollowFunction、Exclude 系/Include 系/Clear 系、SetTimeout/SetMaxEvents/
 * GetStopReason/GetEventCount、Get|SetTrustThreshold、Invalidate、
 * GarbageCollect、UnfollowCurrentThread(Free 期间这些入口按各自的默认值返回或
 * no-op)。
 * **唯一例外是 FollowCurrentThread**: 它是汇编尾跳(劫持调用者返回地址, 成功
 * 路径不返回), 无法配对结束计数 —— 调用方必须保证不与 Free 并发。
 * 所有句柄 API 对 NULL 句柄都是 no-op / 默认值(不再有子集崩溃、子集安全的
 * 不一致)。 */
API AlbStalkerHandle *AlbStalkerNew(void);
API int AlbStalkerFree(AlbStalkerHandle *stalker);

/* transformer 句柄; callback 为 NULL 时使用默认行为(保留全部指令) */
API AlbStalkerTransformerHandle *AlbStalkerTransformerNew(
    AlbStalkerTransformFunc callback, void *user_data);
API void AlbStalkerTransformerFree(AlbStalkerTransformerHandle *transformer);

/* 事件 sink 句柄; event_mask 为 ALB_STALKER_EVENT_* 的按位或 */
API AlbStalkerEventSinkHandle *AlbStalkerEventSinkNew(unsigned int event_mask,
    AlbStalkerEventFunc callback, void *user_data);
API void AlbStalkerEventSinkFree(AlbStalkerEventSinkHandle *sink);

/* 从当前线程开始追踪(调用点之后的执行进入追踪)。
 * 实现是汇编尾跳: 劫持调用者的返回地址, 调用点之后 "返回" 时执行已在插桩态,
 * 本函数正常不返回到它的调用者。因此不能靠"调用后是否到达下一行"判断成败,
 * 也不需要(不能)与 AlbStalkerFree 并发——见上方生命周期注释。 */
API void AlbStalkerFollowCurrentThread(AlbStalkerHandle *stalker,
    AlbStalkerTransformerHandle *transformer, AlbStalkerEventSinkHandle *sink);
API void AlbStalkerUnfollowCurrentThread(AlbStalkerHandle *stalker);

/*
 * 追踪指定线程(跨线程 follow, 对齐 frida 的 Stalker.follow(threadId))。
 *
 * 目标可以是本进程的任意存活线程(tid, 即 gettid(); 不是 pthread_t)。
 * 实现: 通过 ptrace 助手短暂暂停目标线程, 把它的 PC 改到感染桩, 目标恢复后
 * 自己把 exec ctx 写进本线程 TLS 并进入重编译代码; 之后 unfollow 是协作式的
 * (目标在下一个块边界退出插桩, 不会再次暂停它)。
 *
 * 返回(其它线程路径):
 *   ALB_STALKER_FOLLOW_OK      已接管(异步生效)
 *   ALB_STALKER_FOLLOW_ERR_ARG stalker 为 NULL / thread_id <= 0
 *   ERR_THREAD                 线程不存在(已退出, 或不是本进程的线程)
 *   ERR_BUSY                   该线程已在追踪(同一线程只允许一个 exec ctx)
 *   ERR_INJECT                 ptrace 接管失败(权限/竞态/目标已退出)
 *   ERR_NOMEM                  代码空间耗尽, ctx 已丢弃、目标未被改动
 *   ERR_EXCLUDED               目标线程当前 PC 落在用户 Exclude* 区间(该处不
 *                              instrumentation): 不建 ctx, 目标未被改动。排除表
 *                              只影响之后的 follow; 目标离开排除区后可重新 follow。
 *
 * thread_id == 当前线程时退化为 AlbStalkerFollowCurrentThread: 汇编尾跳接管
 * 调用者返回地址, 正常不返回到本函数, 返回值只对"追踪其它线程"有意义。
 * 同一线程不要同时用 FollowThread 与 FollowFunction(每线程一个 ctx)。
 */
API int AlbStalkerFollowThread(AlbStalkerHandle *stalker, int thread_id,
    AlbStalkerTransformerHandle *transformer, AlbStalkerEventSinkHandle *sink);
/* 结束指定线程的追踪: 返回 1 = 找到会话并置 UNFOLLOW_PENDING(目标随后自行退出
 * 插桩), 0 = 没有该线程的会话。thread_id <= 0 返回 0。 */
API int AlbStalkerUnfollowThread(AlbStalkerHandle *stalker, int thread_id);

/* 兼容别名(与 frida 的 gum_stalker_follow/unfollow 同名语义):
 * AlbStalkerFollow == AlbStalkerFollowThread, 返回同样的错误码;
 * AlbStalkerUnfollow 丢弃返回值(需要知道是否找到会话用 UnfollowThread)。 */
API int AlbStalkerFollow(AlbStalkerHandle *stalker, int thread_id,
    AlbStalkerTransformerHandle *transformer, AlbStalkerEventSinkHandle *sink);
API void AlbStalkerUnfollow(AlbStalkerHandle *stalker, int thread_id);

/* AlbStalkerFollowThread 的返回码 */
enum {
  ALB_STALKER_FOLLOW_OK = 0,
  ALB_STALKER_FOLLOW_ERR_ARG = -1,
  ALB_STALKER_FOLLOW_ERR_THREAD = -2,
  ALB_STALKER_FOLLOW_ERR_BUSY = -3,
  ALB_STALKER_FOLLOW_ERR_INJECT = -4,
  ALB_STALKER_FOLLOW_ERR_NOMEM = -5,
  ALB_STALKER_FOLLOW_ERR_STOPPED = -6,
  ALB_STALKER_FOLLOW_ERR_EXCLUDED = -7,
};

/*
 * 便捷入口: 挂住目标函数, 每次进入自动 follow 当前线程、退出自动 unfollow,
 * 从而追踪该函数的完整执行(含它调用的所有代码)。返回 0 成功。
 * 嵌套调用安全; instrument_flags 见 InstrumentFlags。
 *
 * 配对按线程记账(递归安全; 多线程同时进入目标函数时每个线程都被独立 follow,
 * 事件回调可能并发, 回调需自行保证线程安全)。exec ctx 按会话池化复用:
 * unfollow 归还、下次 follow 直接复用(块缓存保留), 超热函数(每秒数万次调用,
 * 含分配器路径上的 libc 函数)可承受 —— 不再是"每次调用重建兆级上下文"。
 * 跟踪范围仍建议用 Exclude/Include 限定: 裸追整个进程的事件量没有意义。
 */
API int AlbStalkerFollowFunction(AlbStalkerHandle *stalker, void *function,
    int instrument_flags, AlbStalkerTransformerHandle *transformer,
    AlbStalkerEventSinkHandle *sink);

/* 卸载一个 AlbStalkerFollowFunction 挂上的函数; 返回 0 成功 */
API int AlbStalkerUnfollowFunction(AlbStalkerHandle *stalker, void *function);

/* 坑见 doc/pitfalls/pitfall-trace-window-timeout-20261004.md（默认 60s 兜底 / 只 disarm 不 unhook）
 *
 * ---- 追踪窗口控制: 超时 / 事件数上限 ----
 *
 * 默认兜底: 未调用 AlbStalkerSetTimeout 的会话在 60s 后自动停止, 防止"忘了停"
 * 的追踪一直占用目标进程; 显式传 0 表示不限时。
 *
 * 计时窗口从**第一次真正 follow** 起算(followFunction 即目标函数第一次被调用的
 * 时刻), 不是从调用本函数起算; 目标函数始终没被调用就一直不计时, 超时自然也不
 * 会触发。触发后框架只做两件事: 停止事件流(解除 followFunction 的自动 follow +
 * unfollow 所有活跃线程)并记录停止原因; **不会** 卸载 FollowFunction 挂上的 hook
 * (目标函数执行中 unhook 不受支持), 彻底撤销仍用 AlbStalkerUnfollowFunction。
 *
 * 想再追一轮: 重新 FollowFunction/Follow(显式 follow = 新会话, 会清掉上一次的停止
 * 状态并按当前 timeout_ms/max_events 重新开窗), 或先调 AlbStalkerSetTimeout 改配置。
 *
 * max_events 在**被追踪线程的 emit/flush 点精确扣减**: 预算用尽后的事件不再投递
 * (已投递量以 max_events 为界; 多线程并发时最多超出 (线程数-1) 条), 停止动作由
 * watchdog 在 ≤50ms 内收尾。
 */
enum {
  ALB_STALKER_STOP_NONE = 0,
  ALB_STALKER_STOP_TIMEOUT = 1,
  ALB_STALKER_STOP_MAX_EVENTS = 2,
  /* 排除区间交接(尾跳/间接跳等非调用转移)离开插桩执行, 会话已无活跃被追线程:
   * 每次交接都计数(get_excluded_handoff_count), 裸 FollowThread/follow_me 会话在
   * 交接后由 watchdog 按本原因停窗。Java 侧 StalkerEvent.stopReason() == 3。
   * 细节见 doc/architecture/stalker.md「过滤表」与
   * doc/pitfalls/pitfall-stalker-exclude-handoff-20261126.md。 */
  ALB_STALKER_STOP_EXCLUDED_HANDOFF = 3,
};

/* 超时毫秒数: >0 生效, 0 不限时; 可在 follow 前设置, 也可在会话中调用(立即开新窗口) */
API int AlbStalkerSetTimeout(AlbStalkerHandle *stalker, int timeout_ms);
/* 事件数上限: 抓到 max_events 条事件即停(0 = 不限, 默认) */
API int AlbStalkerSetMaxEvents(AlbStalkerHandle *stalker, unsigned long max_events);
/* 停止原因(ALB_STALKER_STOP_*): 用户 unfollow / 目标线程退出后保持 NONE */
API int AlbStalkerGetStopReason(AlbStalkerHandle *stalker);
/* 本次窗口内**已生成**(emit)的事件数(窗口开始/重新开窗时清零): 含 sink 尚未取走
 * 的在途批次、也含 sink 侧丢弃的事件, 不能当"listener 已收到"用。超时/上限停止时
 * 的 STOPPED 标记事件不经计数点(列表可能比计数多 1)。 */
API unsigned long AlbStalkerGetEventCount(AlbStalkerHandle *stalker);

/* 过滤: exclude 的区间不被翻译(直接执行原代码), include 是白名单 */
API void AlbStalkerExcludeRange(AlbStalkerHandle *stalker, void *base,
    unsigned long size);

/* 区间白名单: 只有该区间被翻译执行, 其余代码原生跑(与 Java 面的
 * Stalker.include(base,size) 同语义)。一旦 include 非空, 未列入的区间一律
 * 不插桩 —— 分析单个分派循环/解释器核时用它把插桩面收窄到目标代码。
 * 与 exclude 同时命中时 exclude 优先。
 *
 * **arm32 后端限制**: arm(32 位)只有 bail 路径查一次过滤表, Exclude 系与
 * Include 系在那里基本不生效(不会真正收窄插桩)。想在 arm32 上收窄什么, 用
 * **记录过滤**(AlbStalkerTraceOptions::record_ranges, 四个架构都生效), 它不动
 * 插桩范围。 */
API void AlbStalkerIncludeRange(AlbStalkerHandle *stalker, void *base,
    unsigned long size);

/* 排除/包含一个模块的可执行段(name 为模块路径, 子串匹配) */
API void AlbStalkerExcludeModule(AlbStalkerHandle *stalker, const char *name);
API void AlbStalkerIncludeModule(AlbStalkerHandle *stalker, const char *name);

/* 按名称子串匹配可执行区间(文件映射路径或匿名区间名, 如
 * "jit-code-cache"), 只作用于可执行段 */
API void AlbStalkerExcludeNamed(AlbStalkerHandle *stalker,
    const char *name_substr);
API void AlbStalkerIncludeNamed(AlbStalkerHandle *stalker,
    const char *name_substr);

API void AlbStalkerClearExclusions(AlbStalkerHandle *stalker);
API void AlbStalkerClearInclusions(AlbStalkerHandle *stalker);

/* transformer 回调内: 取下一块内指令, 返回 0 表示块结束 */
API int AlbStalkerIteratorNext(AlbStalkerIteratorHandle *iterator,
    AlbStalkerInstruction *instruction);
API void AlbStalkerIteratorKeep(AlbStalkerIteratorHandle *iterator);
/* 在当前指令前插入 callout(如读改寄存器) */
API void AlbStalkerIteratorPutCallout(AlbStalkerIteratorHandle *iterator,
    AlbStalkerCalloutFunc callback, void *user_data);

/* transformer 回调内: 当前指令的文本形式(capstone)。分析 VM/解释器时用它判断
 * 指令语义, 不必自带反汇编器。返回的指针只在**本次 transformer 回调内、下一次
 * AlbStalkerIteratorNext 之前**有效(底层 cs_insn 缓冲复用), 需要保留请自行拷贝。
 * 不可解码时返回 NULL(此时 AlbStalkerInstruction.id 也不可用)。 */
API const char *AlbStalkerIteratorMnemonic(AlbStalkerIteratorHandle *iterator);
API const char *AlbStalkerIteratorOperands(AlbStalkerIteratorHandle *iterator);

/* transformer 回调内: 当前指令读/写的 GPR 掩码, 槽位序与事件 exec.regs 一致
 * (arm64 0-28=x0-x28/29=fp/30=lr/31=sp; arm 0-15=r0-r15; x64 rax..r15; x86
 * eax..edi)。两个输出参数都可传 NULL。返回 0 成功; 无 detail 信息时掩码全 0。 */
API int AlbStalkerIteratorRegMask(AlbStalkerIteratorHandle *iterator,
    unsigned int *read_mask, unsigned int *write_mask);

/* callout 回调内: 按名读写寄存器(x0-x30/fp/lr/sp/pc/nzcv, 见平台文档),
 * 返回 0 成功 */
API int AlbStalkerContextGetRegister(AlbStalkerContextHandle *context,
    const char *name, unsigned long *value);
API int AlbStalkerContextSetRegister(AlbStalkerContextHandle *context,
    const char *name, unsigned long value);
/* 第 nth 个函数参数(前 8 个走寄存器, 其余走栈); 写回走各架构原生位置
 * (寄存器架构写参数寄存器, i386 写栈参)——比按名写寄存器跨架构可移植 */
API unsigned long AlbStalkerContextGetArgument(AlbStalkerContextHandle *context,
    int nth);
API int AlbStalkerContextSetArgument(AlbStalkerContextHandle *context,
    int nth, unsigned long value);

/* 信任阈值: -1 每次校验快照(检测自修改代码, 最慢), 0 不保留快照,
 * >=1 块复用该次数后免检(默认 1) */
API int AlbStalkerGetTrustThreshold(AlbStalkerHandle *stalker);
API void AlbStalkerSetTrustThreshold(AlbStalkerHandle *stalker, int threshold);

/* 使目标地址所在的块失效并重编译(如代码被运行时改写后)。
 * 线程语义: 调用线程自己正被追踪时只作用于该线程的会话; 其它线程(未被追踪的
 * 控制器线程/主线程)调用时对所有被追踪线程生效 —— 可以在控制器线程上安全
 * 调用, 用来响应"目标代码被改写"。已退出线程(tid 已消失/被复用)的会话会被
 * 跳过: 它们的生成代码不会再执行, 由 AlbStalkerGarbageCollect 回收。 */
API void AlbStalkerInvalidate(AlbStalkerHandle *stalker, void *address);

/* 回收已退出线程的追踪上下文; 返回非 0 表示仍有未回收的上下文 */
API int AlbStalkerGarbageCollect(AlbStalkerHandle *stalker);


/*
 * 内置默认 native trace(等价 Java 的 AlbNative.stalkerTraceFunction 一族):
 * 追踪单个 native 函数的运行过程(call/ret/exec/block + 寄存器 + 可选访存字节),
 * 记进定长环形缓冲, 结束后 Dump 成文本/落盘。进程内单会话, 与 Java 面共用同一
 * 个会话槽(混用同一槽位, 换目标互相被拒)。
 *
 * 用法(从 CModule 或宿主 C 代码):
 *
 *   char buf[8192];
 *   if (AlbStalkerTraceStart("libtarget.so", "encrypt", 0, 30000, 0, 0,
 *           "/data/local/tmp/t.log") == 0) {
 *     trigger_the_target();                  // 触发目标执行
 *     AlbStalkerTraceStop();                 // 停窗口 + 落盘
 *   }
 *   AlbStalkerTraceDump(buf, sizeof(buf));   // 文本(符号名/寄存器/访存字节)
 *   AlbStalkerTraceRelease();                // 目标已静止: 释放, 之后可换目标
 *
 * 参数: address != 0 时直接追踪该地址(lib/symbol 忽略); 否则按 lib 名子串 +
 * 符号名解析(先框架 dlopen/dlsym, 再已加载模块表, 最后全模块符号扫描)。
 * timeout_ms < 0 = 默认 60s 兜底, 0 = 不限时; max_events 0 = 不限;
 * log_path 为空/NULL = 不落盘(只能 Dump 取); 每次 Start 声明本次的会话路径
 * (语义见下方"单会话语义"末段)。flags 见下方常量。
 *
 * 延迟 trace(ALB_STALKER_TRACE_FLAG_DELAYED): 目标库尚未加载时先登记, 库被
 * dlopen 加载后自动解析并开始(安装发生在 dlopen 返回其调用方之前); 等待无限期,
 * 期间状态 PENDING, Stop/Release 取消。库已加载但符号暂缺时保持等待(重试解析
 * 只按 lib 名匹配, 不做全模块符号扫描); 库已加载且可解析时立即开始, 与不传
 * DELAYED 等价。延迟要求 lib 名(或 offset), 地址已给定时无延迟语义。
 *
 * 单会话语义: 同目标重复 Start = 更新参数/重开窗口(运行中则幂等返回 0); 换目标
 * 返回 ERR_BUSY, 直到 Release 释放 —— enter/leave 钩子在释放前一直保留(目标
 * 执行中 unhook 不受支持), 因此 Release 的契约是目标已静止。解析到目标但安装
 * 失败时状态停在 FAILED(无记录), 可再次 Start 重试(同/异目标皆可)。
 *
 * log_path 随**会话/窗口**生效(不是进程全局): 每次 Start 声明本次的路径(运行中
 * 同目标重复 Start 也让它生效), 但被拒绝的 Start(参数非法/ERR_BUSY/安装失败)
 * **不会**改写已有会话的落盘路径 —— 写文件、`AlbStalkerTraceStatus.log_path` 与
 * `AlbStalkerTraceDumpFd` 用的都是会话自己的路径。
 */
enum {
  /* 只记录主线程(其余线程进入目标函数不触发追踪) */
  ALB_STALKER_TRACE_FLAG_MAIN_THREAD_ONLY = 0x1,
  /* 不记录访存指令读/写的数据(默认记录: 读侧到访问地址读内存, 写侧从源
   * 寄存器/立即数重建, 见 default_trace.h 的 ALB_TRACE_REC_MEM) */
  ALB_STALKER_TRACE_FLAG_MEM_BYTES_OFF = 0x2,
  /* 目标库未加载时先登记, 加载后自动开始(等待无限期, Stop/Release 取消) */
  ALB_STALKER_TRACE_FLAG_DELAYED = 0x4,

  /* 记录-回放档(第 2 档, arm64): 运行期只记块入口快照/访存日志/分支结局,
   * 完整事件流由 format/DumpFd 离线合成 —— **文本**输出与默认档逐字节一致,
   * NDJSON 由同一份合成流逐条格式化。
   * 与 MEM_BYTES_OFF 组合是非法的(离线合成需要每条访存指令的 EA/数据):
   * Start/StartEx 直接返回 ALB_STALKER_TRACE_ERR_ARG, 不会"开始成功但导出空结果"。 */
  ALB_STALKER_TRACE_FLAG_REPLAY = 0x8,
};

/* 会话状态(AlbStalkerTraceState) */
enum {
  ALB_STALKER_TRACE_NONE = 0,    /* 无会话 */
  ALB_STALKER_TRACE_PENDING = 1, /* DELAYED 已登记, 等待目标库加载 */
  ALB_STALKER_TRACE_RUNNING = 2, /* 追踪窗口进行中 */
  ALB_STALKER_TRACE_STOPPED = 3, /* 已停止(记录仍可 Dump/落盘) */
  ALB_STALKER_TRACE_FAILED = 4,  /* 延迟登记最终失败(解析到目标但安装失败), 无记录 */
};

/* AlbStalkerTraceStart 的返回: 0 = 已开始, 1 = 已登记等待(DELAYED), 负数 = 错误 */
enum {
  ALB_STALKER_TRACE_ERR_ARG = -1,       /* 参数非法(目标为空/offset 为 0 等) */
  ALB_STALKER_TRACE_ERR_NOT_FOUND = -2, /* 非延迟: 目标解析不到 */
  ALB_STALKER_TRACE_ERR_START = -3,     /* 解析到目标但启动失败(过滤/引擎/装钩) */
  ALB_STALKER_TRACE_ERR_BUSY = -4,      /* 单会话: 已有会话且目标不同 */
  ALB_STALKER_TRACE_ERR_TRIGGER = -5,   /* DELAYED 但装不上库加载触发器(无 libc/linker 环境) */
  ALB_STALKER_TRACE_ERR_MEMORY = -6,    /* 内存不足(登记条目/落盘路径分配失败) */
};

/* 启动/登记; 返回 0 已开始 / 1 已登记等待 / 负错误码(见上) */
API int AlbStalkerTraceStart(const char *lib_name, const char *symbol_name,
    void *address, int timeout_ms, unsigned long max_events, unsigned int flags,
    const char *log_path);

/* 按模块内偏移启动/登记: offset 为 ELF 虚拟地址(IDA/readelf 里的 vaddr), 实际
 * 地址 = 模块基址 + offset; 给符号拿不到(未导出/被裁剪)的目标用。其余语义同上 */
API int AlbStalkerTraceStartOffset(const char *lib_name, unsigned long offset,
    int timeout_ms, unsigned long max_events, unsigned int flags,
    const char *log_path);

/* 停止窗口 / 取消延迟登记, 并落盘(已停未落盘时补写); 返回 1 = 有动作, 0 = 无 */
API int AlbStalkerTraceStop(void);

/* 彻底释放会话(含取消延迟登记), 之后可换目标; 返回 1 = 释放了会话/登记, 0 = 无。
 * 契约: 目标函数已静止(不在执行中)—— 释放会卸载其 enter/leave 钩子 */
API int AlbStalkerTraceRelease(void);

/* 状态(ALB_STALKER_TRACE_*); 停止原因(ALB_STALKER_STOP_*, 无会话返回 -1) */
API int AlbStalkerTraceState(void);
API int AlbStalkerTraceGetStopReason(void);

/* 状态 JSON(running/started/pending/target/lib_path/log_path/stop_reason/...),
 * 与 Java 面同一份。写入调用方缓冲(NUL 结尾; 放不下则截断但保证终止), 返回应有
 * 长度(不含 NUL): 返回值 >= size 表示被截断, 用更大缓冲重试。buffer 为 NULL 或
 * size 为 0 时只返回长度。
 *
 * log_path/file_written 描述**当前会话(或等待登记)自己的选项**: 空闲(无会话、
 * 无延迟登记)时 log_path 为空串、file_written=false, 不回放上一次 Start 用过的
 * 路径; 被拒绝的 Start 不会改变这里回报的值。 */
API int AlbStalkerTraceStatus(char *buffer, unsigned long size);

/* 格式化 trace 文本(追踪过程, 语义同 Java 的 stalkerTraceDump); 缓冲约定同上;
 * 未启动/无记录时写入空串并返回 0 */
API int AlbStalkerTraceDump(char *buffer, unsigned long size);


/*
 * ---- 通用 trace 会话(面向 VM / 解释器分析的公开面, 追加 API) ----
 *
 * AlbStalkerTraceStart 的目标只能是"一个函数"(挂 enter/leave)。分析 VM 分派
 * 循环/解释器核时目标往往是一段代码而不是入口明确的函数, 而且只想要分派区间
 * 内的执行(callee 的语义事件会把环冲掉)。本组 API 在原有会话上补三件事:
 *
 *   1. 目标三类: 函数地址 / 模块内偏移 / **线程**(追该线程接下来的执行, 不挂
 *      任何 hook, 也不再受限"目标函数被调用")。
 *   2. record_ranges: **记录过滤**——只记录 pc 落在这些区间的记录。它与插桩面的
 *      exclude/include 正交: 插桩范围不变(被追踪代码的语义与执行路径完全保真),
 *      只是不把无关记录写进环。给了显式区间时代替默认的"非系统库 + 目标模块"
 *      策略(框架自身库仍永远剔除)。
 *   3. 输出可选文本或 NDJSON, 可落 log_path 或按需取走(便于"触发 → 拉文件 →
 *      离线解析")。
 *
 * 典型用法(VM 分析):
 *
 *   AlbStalkerTraceOptions opt = {0};
 *   opt.size = sizeof(opt);
 *   opt.thread_id = worker_tid;             // 或 opt.address = dispatch_loop;
 *   AlbStalkerRange range = {vm_text_lo, vm_text_hi};
 *   opt.record_ranges = &range;
 *   opt.record_range_count = 1;
 *   opt.ring_cells = 65536;
 *   opt.log_path = "/data/local/tmp/vm.ndjson";
 *   opt.log_format = ALB_STALKER_TRACE_LOG_NDJSON;
 *   if (AlbStalkerTraceStartEx(&opt) == 0) { ...触发 VM... }
 *   AlbStalkerTraceStop();                  // 停窗 + 落盘
 *   AlbStalkerTraceRelease();
 *
 * 边界(不要指望):
 *  - **没有**"哪个线程进入这段区间就自动追"——引擎没有区间入口探针。线程目标
 *    只追跟随时刻已存在的那条线程; 其它线程进入区间要么逐个 FollowThread, 要么
 *    从触发点 FollowCurrentThread。
 *  - 线程目标下 Stop/Release 只置 UNFOLLOW_PENDING, 目标在下一个块边界才真正
 *    退出插桩(协作式), 和显式 UnfollowThread 同语义。
 *  - 不支持 ALB_STALKER_TRACE_FLAG_DELAYED(延迟登记按库名等待, 与线程目标/
 *    记录区间语义冲突); 需要延迟就用原 AlbStalkerTraceStart。
 *  - thread_id 不能是**调用线程自身**(追自己走汇编尾跳、不返回, 会话 API 无法
 *    承载; 当前线程请用 AlbStalkerFollowCurrentThread), 传自身 tid 返回 ERR_ARG。
 *  - record_ranges 与 ring_cells 在建立会话时定死: 同目标重新 Start 时若区间
 *    不同返回 ERR_BUSY(先 Release 再开新会话); ring_cells 不跟随新窗口。
 */
typedef struct AlbStalkerRange {
  unsigned long start; /* 闭 */
  unsigned long end;   /* 开 */
} AlbStalkerRange;

/* log_format 取值 */
enum {
  ALB_STALKER_TRACE_LOG_TEXT = 0,   /* 人类可读文本(同 AlbStalkerTraceDump) */
  ALB_STALKER_TRACE_LOG_NDJSON = 1, /* 每行一个 JSON 对象, 便于离线解析 */
};

typedef struct AlbStalkerTraceOptions {
  /* = sizeof(AlbStalkerTraceOptions)。实现按这个值只读取调用方声明过的字段,
   * 后续追加字段时老调用方仍可用。 */
  unsigned int size;

  /* ---- 目标(优先级: thread_id > address > lib_name+symbol_name > lib_name+offset) ---- */
  void *address;             /* 函数地址; 0 = 按 lib/symbol 或 lib/offset 解析 */
  const char *lib_name;      /* 模块路径子串 */
  const char *symbol_name;   /* 符号名; NULL 且 offset != 0 = 按模块内偏移 */
  unsigned long offset;      /* ELF 虚拟地址(模块基址 + offset) */
  int thread_id;             /* > 0 = 追踪该线程(与函数目标互斥) */

  /* ---- 记录与会话参数 ---- */
  unsigned int flags;        /* ALB_STALKER_TRACE_FLAG_* */
  int timeout_ms;            /* < 0 = 默认 60s 兜底; 0 = 不限时 */
  unsigned long max_events;  /* 0 = 不限 */
  unsigned int event_mask;   /* 0 = CALL|RET|BLOCK|EXEC */
  unsigned int ring_cells;   /* 0 = 默认(64 位 16384 / 32 位 8192); 上限 1<<20 */

  /* ---- 记录过滤(NULL/0 = 默认策略: 非系统库 + 目标所在模块) ---- */
  const AlbStalkerRange *record_ranges;
  unsigned int record_range_count;

  /* ---- 数据断点: MEM EA 过滤(2026-11-11) ----
   * 非空时只投递"EA 落在这些区间的访存对(EXEC+MEM)"进环, 其余入环前丢弃:
   * 适用于"谁写了这块内存"的定位(VM/VMP 分析) —— 1M cells 在 1M ev/s 下只够
   * 0.96 秒, 按 EA 过滤后环只装目标访存, 采集窗口拉到分钟级。
   * record_mem_drop_other: 1 = 数据断点语义(连非访存 EXEC/BLOCK 也丢),
   * 0 = 只丢未命中的访存对。
   * **与回放档(ALB_STALKER_TRACE_FLAG_REPLAY)互斥**: EA 过滤会丢掉回放合成
   * 所需的 MEM/BLOCK 控制记录, 该组合按参数错误拒绝(ERR_ARG)。
   * 区间在建立会话时定死(同 record_ranges), 换区间要 Release 后重开。
   * 生效范围: 快记录 flush(arm64 快记录后端) 与慢路径 ingest(CALL/RET/BLOCK 等
   * 事件)同口径过滤; 慢路径拿不到 EA 时(如 mem_bytes=false)按"无访存"处理
   * (drop_other 时丢、否则保留)。 */
  const AlbStalkerRange *record_mem_ranges;
  unsigned int record_mem_range_count;
  unsigned int record_mem_drop_other;

  /* ---- 输出 ---- */
  /* NULL/空 = 不落盘。明文路径, 本调用内做定长拷贝(超长截断), 返回后即可释放;
   * 只对**本次会话/窗口**生效, 被拒绝的 Start 不会改写已有会话的路径 */
  const char *log_path;
  int log_format;            /* ALB_STALKER_TRACE_LOG_* */
} AlbStalkerTraceOptions;

/* 启动/登记(参数见上)。返回码与 AlbStalkerTraceStart 相同:
 * 0 = 已开始 / 1 = 已登记等待(DELAYED) / 负 = ALB_STALKER_TRACE_ERR_*。
 * options 只在本调用内读取(内部会拷贝需要的部分), 调用返回后即可释放。 */
API int AlbStalkerTraceStartEx(const AlbStalkerTraceOptions *options);

/* NDJSON 形式的记录(每行一个对象)。缓冲约定同 AlbStalkerTraceDump。
 * 字段: i=全局序号, t=tid, k=call|ret|exec|block|mem|stopped, d=depth,
 *       pc=记录地址, tg=目标(call), loc/tgs=符号化文本, rm=GPR 掩码,
 *       r={寄存器名:十六进制} (EXEC/CALL/RET), insn=指令文本(EXEC),
 *       m={ea,sz,dir,v,src,partial} (MEM), reason(stopped)。
 *
 * 两条解析约定(离线分析按这个绑定):
 *  - `mem` 行**紧跟**在产生它的 `exec` 行之后(两行的 pc 相同): 看到 mem 就挂到
 *    上一条 exec 上。`m.v` 是小端载荷的 hex, 长度见 `sz`(读=访问前快照, 写=落地
 *    字节; `dir` 里带 `*` 表示写值不可重建、给的是写前快照)。
 *  - 序号 `i` 连续递增; 环溢出后从 `总条数-环容量` 开始(缺口只在极端并发下出现,
 *    正常情况下用 `dropped` 判断是否丢过记录)。 */
API int AlbStalkerTraceDumpNdjson(char *buffer, unsigned long size);

/* 把记录(按 log_format 选择的格式)流式写入 fd; 返回写入字节数, <0 = 错误。
 * 大 trace 用它避免"先整份拷进调用方缓冲": 典型是写管道/套接字或直接落文件。
 * 只有会话静止(已 Stop)时才保证记录一致; 运行中写可能读到个别撕裂记录。 */
API int AlbStalkerTraceDumpFd(int fd);


/* 日志优先级, 取值与 android_LogPriority 一致 */
enum {
  ALB_LOG_VERBOSE = 2,
  ALB_LOG_DEBUG = 3,
  ALB_LOG_INFO = 4,
  ALB_LOG_WARN = 5,
  ALB_LOG_ERROR = 6,
  ALB_LOG_FATAL = 7,
};

/* 日志输出: Android 走 logcat, 其余走 stdout, 自动换行。 */
API void AlbLog(const char *tag, const char *fmt, ...);

/* 同 AlbLog, 可指定优先级(ALB_LOG_*); 非 Android 平台忽略优先级。 */
API void AlbLogPrio(int prio, const char *tag, const char *fmt, ...);

/* 插件 ABI 表版本。
 *
 * 规则:向 AlbatrossApi 追加任何字段,都必须同时 bump 这个版本号,并把
 * ALBATROSS_API_TABLE_POINTER_FIELDS 改成新的字段个数(改了布局却没改这个常数时,
 * 下面的 static_assert 会直接编译失败,防止再次漂移)。
 *
 * 为什么必须 bump:老库的表更短,插件读尾部字段会静默拿到垃圾指针(真机崩过一次,
 * 见 doc/framework_feedback/bug-api-table-struct-size-20261003.md);版本号 + 字段数
 * 是插件在 entry 里"明确拒绝老库"的依据,写法见 AlbatrossApiCheck()。
 *
 * v1: 早期表(字段到 register_api 为止);v2: 追加 CModule / Stalker / 库加载回调 /
 *     延迟 hook / get_module_base 之后的现表;v3: 追加 android_load_jvm;
 *     v4: 追加 stalker_set_timeout / set_max_events / get_stop_reason / get_event_count;
 *     v5: 追加 target_uses_indirect_return;
 *     v6: 追加内置默认 trace 一族(AlbStalkerTrace*);
 *     v7: 追加 rwbp watch 一族 + journal(AlbRwbpWatch* / AlbRwbpWatchJournal*);
 *     v8: 追加 PLT hook 一族(AlbPltHook* / AlbPltUnhook / AlbPltAddIgnore);
 *     v9: 追加系统调用扫描 / 条件 hook 一族(AlbSyscall*);
 *     v10: 追加 local/hidden 符号解析(AlbResolveModuleSymbol);
 *     v11: 追加 stalker 跨线程 follow 一等公民入口
 *          (AlbStalkerFollowThread / AlbStalkerUnfollowThread).
 *     v12: 追加 VM/解释器分析面: stalker_context_set_argument(补齐既有实现)、
 *          stalker_include_range、iterator mnemonic/operands/reg_mask、
 *          stalker_trace_start_ex / dump_ndjson / dump_fd.
 *     v13: 追加 Java 方法 hook（C/C++ 回调）: java_hook_method / java_hook_member /
 *          java_hook_unhook / java_hook_unhook_all + 24 个 java_call_frame_* 现场访问器.
 *     v14: 追加主动调用 Java: java_call（AlbJavaCall 包装，非 Java 线程自动
 *          attach/detach）/ java_find_class（loader 感知的类查找）.
 *     v15: 追加 java_call_ex（AlbJavaCallEx：框架状态与 fn 返回值分开报）.
 *     v16: 追加基本类型返回值/异常读取（java_call_frame_get_result_{int,long,float,double} /
 *          java_call_frame_get_throwable）、指定 loader 类查找（java_find_class_in_loader）、
 *          异常文本格式化（java_describe_exception）.
 */
enum {
  ALBATROSS_API_TABLE_VERSION = 16,
};

/* 本版本表的"指针字段"个数;静断用「2 个 u32 + N 个指针」表达,与 32/64 位无关 */
#define ALBATROSS_API_TABLE_POINTER_FIELDS 177

/*
 * Stable plugin ABI. Keep the existing field order and only append new fields.
 * 追加字段 = bump ALBATROSS_API_TABLE_VERSION + 更新 ALBATROSS_API_TABLE_POINTER_FIELDS
 * (漏改会被下面的静态断言拦下)。兼容性判定用 AlbatrossApiCheck / ALBATROSS_API_HAS_FIELD,
 * 不要用 "abi_version == ALBATROSS_API_TABLE_VERSION":表只追加,新库配老插件是合法的。
 */
typedef struct AlbatrossApi {
  unsigned int abi_version;
  unsigned int struct_size;

  int (*get_version)(void);

  void *(*dlsym)(void *handle, const char *name);

  void *(*dlopen)(int pid, const char *libpath, int flags);

  void *(*dlopen_self)(const char *libpath, int flags);

  int (*dlclose)(void *handle);

  void *(*iter_symbol)(void *handle, search_func func, void *data);

  void (*enumerate_modules)(int pid, search_func callback, void *data);

  int (*transaction_begin)(void);

  int (*transaction_end)(void);

  void (*transaction_force_end)(void);

  int (*hook_func)(void *address, void *replace_func, void **origin_func);

  void *(*get_backup)(void *address);

  int (*unhook)(void *address);

  long (*hook_instrument)(void *address, enter_listener on_enter,
      leave_listener on_leave, DetachCallback on_detach, void *user_data,
      int instrument_flags);

  int (*unhook_instrument)(void *address, long listener_id);

  unsigned long (*get_nth_argument)(InvocationContext *invocation_context, int nth);

  unsigned long (*get_reg_value)(InvocationContext *invocation_context, int reg);

  unsigned long (*get_result)(InvocationContext *invocation_context);

  unsigned long (*get_sp)(InvocationContext *invocation_context);

  void (*set_nth_argument)(InvocationContext *invocation_context, int nth,
      unsigned long value);

  void (*set_reg_value)(InvocationContext *invocation_context, int reg,
      unsigned long value);

  void (*set_return_result)(InvocationContext *invocation_context,
      unsigned long long value);

  void (*set_user_data)(InvocationContext *invocation_context, void *data);

  void *(*get_user_data)(InvocationContext *invocation_context);

  void *(*get_func)(InvocationContext *invocation_context);

  void (*destroy)(void);

  int (*android_init)(void *env, void *albatross_class);

  int (*ocean_init)(void *env, void *ocean_tracer);

  int (*android_init_native)(void *env, void *art_handler, int method_count);

  int (*android_load_dex)(const char *dex_path, const char *lib_path,
      const char *register_class, const char *class_name, int flags,
      const char *loader_symbol_name, const char *param1, int param2);

  void *(*get_current_jni_env)(void);

  WatchHandler *(*watch_memory)(void *address, unsigned long memory_size,
      void *userdata, AlbPageProtection access_mask, WatchCallback callback);

  void (*watch_remove)(WatchHandler **context);

  int (*register_api)(void *server, void *address, const ArgType *args, unsigned char argCount,
      ArgType ret, const char *callName, int overwrite);

  unsigned long (*get_named_reg_value)(InvocationContext *invocation_context,
      const char *reg_name);

  void (*set_named_reg_value)(InvocationContext *invocation_context,
      const char *reg_name, unsigned long value);

  AlbCModule *(*compile_cmodule)(const char *source, const char *options,
      const char **symbol_names, void **symbol_addrs, int symbol_count,
      char *error, int error_size);

  void *(*cmodule_get_symbol)(AlbCModule *module, const char *name);

  void (*cmodule_free)(AlbCModule *module);

  void (*log)(const char *tag, const char *fmt, ...);

  void (*log_prio)(int prio, const char *tag, const char *fmt, ...);

  /* Stalker (动态代码追踪), 语义见上方函数注释 */
  AlbStalkerHandle *(*stalker_new)(void);

  int (*stalker_free)(AlbStalkerHandle *stalker);

  AlbStalkerTransformerHandle *(*stalker_transformer_new)(
      AlbStalkerTransformFunc callback, void *user_data);

  void (*stalker_transformer_free)(AlbStalkerTransformerHandle *transformer);

  AlbStalkerEventSinkHandle *(*stalker_event_sink_new)(unsigned int event_mask,
      AlbStalkerEventFunc callback, void *user_data);

  void (*stalker_event_sink_free)(AlbStalkerEventSinkHandle *sink);

  void (*stalker_follow_current_thread)(AlbStalkerHandle *stalker,
      AlbStalkerTransformerHandle *transformer,
      AlbStalkerEventSinkHandle *sink);

  void (*stalker_unfollow_current_thread)(AlbStalkerHandle *stalker);

  int (*stalker_follow)(AlbStalkerHandle *stalker, int thread_id,
      AlbStalkerTransformerHandle *transformer,
      AlbStalkerEventSinkHandle *sink);

  void (*stalker_unfollow)(AlbStalkerHandle *stalker, int thread_id);

  int (*stalker_follow_function)(AlbStalkerHandle *stalker, void *function,
      int instrument_flags, AlbStalkerTransformerHandle *transformer,
      AlbStalkerEventSinkHandle *sink);

  int (*stalker_unfollow_function)(AlbStalkerHandle *stalker, void *function);

  void (*stalker_exclude_range)(AlbStalkerHandle *stalker, void *base,
      unsigned long size);

  void (*stalker_exclude_module)(AlbStalkerHandle *stalker, const char *name);

  void (*stalker_include_module)(AlbStalkerHandle *stalker, const char *name);

  void (*stalker_exclude_named)(AlbStalkerHandle *stalker,
      const char *name_substr);

  void (*stalker_include_named)(AlbStalkerHandle *stalker,
      const char *name_substr);

  void (*stalker_clear_exclusions)(AlbStalkerHandle *stalker);

  void (*stalker_clear_inclusions)(AlbStalkerHandle *stalker);

  int (*stalker_iterator_next)(AlbStalkerIteratorHandle *iterator,
      AlbStalkerInstruction *instruction);

  void (*stalker_iterator_keep)(AlbStalkerIteratorHandle *iterator);

  void (*stalker_iterator_put_callout)(AlbStalkerIteratorHandle *iterator,
      AlbStalkerCalloutFunc callback, void *user_data);

  int (*stalker_context_get_register)(AlbStalkerContextHandle *context,
      const char *name, unsigned long *value);

  int (*stalker_context_set_register)(AlbStalkerContextHandle *context,
      const char *name, unsigned long value);

  unsigned long (*stalker_context_get_argument)(
      AlbStalkerContextHandle *context, int nth);

  int (*stalker_get_trust_threshold)(AlbStalkerHandle *stalker);

  void (*stalker_set_trust_threshold)(AlbStalkerHandle *stalker,
      int threshold);

  void (*stalker_invalidate)(AlbStalkerHandle *stalker, void *address);

  int (*stalker_garbage_collect)(AlbStalkerHandle *stalker);

  /* 库加载通知与延迟 hook, 语义见上方函数注释 */
  long (*register_library_callback)(const char *lib_filter,
      library_load_listener listener, void *user_data);

  int (*unregister_library_callback)(long id);

  long (*hook_func_delayed)(const char *lib_name, const char *symbol_name,
      void *replace_func, delayed_hook_callback on_result, void *user_data);

  long (*hook_instrument_delayed)(const char *lib_name, const char *symbol_name,
      enter_listener on_enter, leave_listener on_leave, DetachCallback on_detach,
      delayed_hook_callback on_result, void *user_data, int instrument_flags);

  int (*get_delayed_hook_state)(long id);

  void *(*get_delayed_hook_address)(long id);

  void *(*get_delayed_hook_backup)(long id);

  int (*cancel_delayed_hook)(long id);

  /* 按偏移的延迟 hook, 语义见上方函数注释 */
  long (*hook_func_delayed_offset)(const char *lib_name, unsigned long offset,
      void *replace_func, delayed_hook_callback on_result, void *user_data);

  long (*hook_instrument_delayed_offset)(const char *lib_name, unsigned long offset,
      enter_listener on_enter, leave_listener on_leave, DetachCallback on_detach,
      delayed_hook_callback on_result, void *user_data, int instrument_flags);

  void *(*get_module_base)(void *handle);

  /* 无 Java VM 进程里创建 JVM(见 android_load_jvm 注释), 返回 JvmLoadResult */
  int (*android_load_jvm)(const char *libart_path, const char *classpath,
      const char *library_path, int flags);

  /* 追踪窗口控制: 超时 / 事件数上限, 语义见上方函数注释(追加字段, 不改已有顺序) */
  int (*stalker_set_timeout)(AlbStalkerHandle *stalker, int timeout_ms);

  int (*stalker_set_max_events)(AlbStalkerHandle *stalker,
      unsigned long max_events);

  int (*stalker_get_stop_reason)(AlbStalkerHandle *stalker);

  unsigned long (*stalker_get_event_count)(AlbStalkerHandle *stalker);

  /* 目标是否走间接返回(sret)约定, 语义同 AlbatrossTargetUsesIndirectReturn(追加字段) */
  int (*target_uses_indirect_return)(void *address);

  /* 内置默认 native trace, 语义见上方 AlbStalkerTrace* 注释(追加字段, 不改已有顺序) */
  int (*stalker_trace_start)(const char *lib_name, const char *symbol_name,
      void *address, int timeout_ms, unsigned long max_events,
      unsigned int flags, const char *log_path);

  int (*stalker_trace_start_offset)(const char *lib_name, unsigned long offset,
      int timeout_ms, unsigned long max_events, unsigned int flags,
      const char *log_path);

  int (*stalker_trace_stop)(void);

  int (*stalker_trace_release)(void);

  int (*stalker_trace_state)(void);

  int (*stalker_trace_get_stop_reason)(void);

  int (*stalker_trace_status)(char *buffer, unsigned long size);

  int (*stalker_trace_dump)(char *buffer, unsigned long size);

  /* rwbp 内核读写断点一族 + journal（追加字段, 不改已有顺序; 语义见上方
   * AlbRwbpWatch* / AlbRwbpWatchJournal* 注释） */
  int (*rwbp_watch_supported)(void);

  int (*rwbp_watch_add)(int tid, void *address, unsigned long size, int type);

  int (*rwbp_watch_del)(int tid, void *address);

  int (*rwbp_watch_enable)(unsigned int ring_pages);

  int (*rwbp_watch_enable_v2)(const AlbRwbpWatchEnableOptions *options);

  int (*rwbp_watch_drain)(AlbRwbpWatchEvent *events, int max_events);

  int (*rwbp_watch_drain_v2)(AlbRwbpWatchEventV2 *events, int max_events);

  int (*rwbp_watch_status)(unsigned long *written, unsigned long *dropped, int *pid_filter);

  int (*rwbp_watch_status_v2)(AlbRwbpWatchStatsV2 *out);

  int (*rwbp_watch_stop)(void);

  int (*rwbp_watch_journal_start)(const AlbRwbpWatchJournalOptions *options);

  int (*rwbp_watch_journal_stop)(void);

  int (*rwbp_watch_journal_status)(AlbRwbpWatchJournalStats *out);

  /* PLT hook 一族（追加字段, 不改已有顺序; 语义见上方 AlbPlt* 注释） */
  AlbPltStub (*plt_hook_single)(const char *caller_path_name, const char *callee_path_name,
      const char *sym_name, void *new_func, alb_plt_hooked_callback hooked, void *hooked_arg);

  AlbPltStub (*plt_hook_all)(const char *callee_path_name, const char *sym_name, void *new_func,
      alb_plt_hooked_callback hooked, void *hooked_arg);

  AlbPltStub (*plt_hook_partial)(alb_plt_caller_filter caller_filter, void *caller_filter_arg,
      const char *callee_path_name, const char *sym_name, void *new_func,
      alb_plt_hooked_callback hooked, void *hooked_arg);

  int (*plt_unhook)(AlbPltStub stub);

  int (*plt_add_ignore)(const char *caller_path_name);

  /* 系统调用扫描 / 条件 hook 一族（追加字段, 不改已有顺序; 语义见上方
   * “系统调用扫描 / hook”节） */
  long (*syscall_scan)(const char *module_filter, unsigned int flags,
      AlbSyscallScanCallback callback, void *user_data);

  int (*syscall_inspect)(const void *address, AlbSyscallSite *site_out);

  long (*syscall_hook_scan)(const AlbSyscallHookScanOptions *options);

  long (*syscall_hook_site)(const AlbSyscallSite *site, AlbSyscallHookCallback on_enter,
      AlbSyscallHookCallback on_leave, void *user_data, unsigned int flags);

  long (*syscall_hook_address)(void *address, AlbSyscallHookCallback on_enter,
      AlbSyscallHookCallback on_leave, void *user_data, unsigned int flags);

  int (*syscall_unhook)(long hook_id);

  int (*syscall_unhook_all)(void);

  unsigned long (*syscall_context_get_number)(AlbSyscallContext *context);

  int (*syscall_context_set_number)(AlbSyscallContext *context, unsigned long number);

  unsigned long (*syscall_context_get_argument)(AlbSyscallContext *context, int nth);

  int (*syscall_context_set_argument)(AlbSyscallContext *context, int nth,
      unsigned long value);

  unsigned long (*syscall_context_get_register)(AlbSyscallContext *context,
      const char *name);

  int (*syscall_context_set_register)(AlbSyscallContext *context, const char *name,
      unsigned long value);

  const AlbSyscallSite *(*syscall_context_get_site)(AlbSyscallContext *context);

  void *(*syscall_context_get_user_data)(AlbSyscallContext *context);

  /* local/hidden 符号解析（追加字段, 不改已有顺序; 语义见上方
   * AlbResolveModuleSymbol 注释） */
  int (*resolve_module_symbol)(const char *module, const char *name, void **out);

  /* stalker 跨线程 follow（追加字段, v11; 语义/返回码见 AlbStalkerFollowThread） */
  int (*stalker_follow_thread)(AlbStalkerHandle *stalker, int thread_id,
      AlbStalkerTransformerHandle *transformer,
      AlbStalkerEventSinkHandle *sink);

  int (*stalker_unfollow_thread)(AlbStalkerHandle *stalker, int thread_id);

  /* VM/解释器分析面（追加字段, v12; 语义见上方各函数注释） */
  int (*stalker_context_set_argument)(AlbStalkerContextHandle *context, int nth,
      unsigned long value);

  void (*stalker_include_range)(AlbStalkerHandle *stalker, void *base,
      unsigned long size);

  const char *(*stalker_iterator_mnemonic)(AlbStalkerIteratorHandle *iterator);

  const char *(*stalker_iterator_operands)(AlbStalkerIteratorHandle *iterator);

  int (*stalker_iterator_reg_mask)(AlbStalkerIteratorHandle *iterator,
      unsigned int *read_mask, unsigned int *write_mask);

  int (*stalker_trace_start_ex)(const AlbStalkerTraceOptions *options);

  int (*stalker_trace_dump_ndjson)(char *buffer, unsigned long size);

  int (*stalker_trace_dump_fd)(int fd);

  /* Java 方法 hook（C/C++ 回调；追加字段, v13）。
   * 语义见上方 "Java 方法 hook（C/C++ 回调）" 段；引擎与 Java 侧 hookMethod
   * 同一条（trampoline → Java 桥 → nDispatch*），所以表里这族只在 Android 上
   * 非空（非 Android 平台是返回 ALB_JAVA_HOOK_ERR_NO_VM 的桩）。 */
  long long (*java_hook_method)(const AlbJavaHookOptions *options);

  long long (*java_hook_member)(void *member, const AlbJavaHookCallback *callback,
      void *user_data, unsigned int flags);

  int (*java_hook_unhook)(long long hook_id);

  /* 批量卸载本进程全部 C hook（追加字段, v13; 语义见 AlbJavaUnhookAll） */
  int (*java_hook_unhook_all)(void);

  /* 调用现场访问（追加字段, v13; 顺序与上面的 AlbJavaCallFrame* 声明一致） */
  void *(*java_call_frame_get_env)(AlbJavaCallFrame *frame);

  void *(*java_call_frame_get_declaring_class)(AlbJavaCallFrame *frame);

  void *(*java_call_frame_get_this)(AlbJavaCallFrame *frame);

  int (*java_call_frame_get_param_count)(AlbJavaCallFrame *frame);

  int (*java_call_frame_is_static)(AlbJavaCallFrame *frame);

  int (*java_call_frame_get_return_type)(AlbJavaCallFrame *frame);

  int (*java_call_frame_get_param_int)(AlbJavaCallFrame *frame, int index);

  long long (*java_call_frame_get_param_long)(AlbJavaCallFrame *frame, int index);

  float (*java_call_frame_get_param_float)(AlbJavaCallFrame *frame, int index);

  double (*java_call_frame_get_param_double)(AlbJavaCallFrame *frame, int index);

  void *(*java_call_frame_get_param_object)(AlbJavaCallFrame *frame, int index);

  void (*java_call_frame_set_param_int)(AlbJavaCallFrame *frame, int index, int value);

  void (*java_call_frame_set_param_long)(AlbJavaCallFrame *frame, int index,
      long long value);

  void (*java_call_frame_set_param_float)(AlbJavaCallFrame *frame, int index, float value);

  void (*java_call_frame_set_param_double)(AlbJavaCallFrame *frame, int index,
      double value);

  void (*java_call_frame_set_param_object)(AlbJavaCallFrame *frame, int index, void *value);

  void (*java_call_frame_set_result_int)(AlbJavaCallFrame *frame, int value);

  void (*java_call_frame_set_result_long)(AlbJavaCallFrame *frame, long long value);

  void (*java_call_frame_set_result_float)(AlbJavaCallFrame *frame, float value);

  void (*java_call_frame_set_result_double)(AlbJavaCallFrame *frame, double value);

  void (*java_call_frame_set_result_object)(AlbJavaCallFrame *frame, void *value);

  void *(*java_call_frame_get_result_object)(AlbJavaCallFrame *frame);

  void (*java_call_frame_set_throwable)(AlbJavaCallFrame *frame, void *throwable);

  int (*java_call_frame_invoke_original)(AlbJavaCallFrame *frame);

  /* 主动调用 Java（追加字段, v14; 语义见上面的 "主动调用 Java" 段） */
  int (*java_call)(AlbJavaCallFn fn, void *user_data);

  void *(*java_find_class)(void *env, const char *class_name);

  /* 追加字段, v15: 框架状态与 fn 返回值分开报 */
  int (*java_call_ex)(AlbJavaCallFn fn, void *user_data, int *fn_result);

  /* 追加字段, v16: 补齐基本类型返回值/异常读取、指定 loader 类查找、异常文本格式化 */
  int (*java_call_frame_get_result_int)(AlbJavaCallFrame *frame);

  long long (*java_call_frame_get_result_long)(AlbJavaCallFrame *frame);

  float (*java_call_frame_get_result_float)(AlbJavaCallFrame *frame);

  double (*java_call_frame_get_result_double)(AlbJavaCallFrame *frame);

  void *(*java_call_frame_get_throwable)(AlbJavaCallFrame *frame);

  void *(*java_find_class_in_loader)(void *env, const char *class_name, void *class_loader);

  int (*java_describe_exception)(void *env, char *buf, int buf_size);
} AlbatrossApi;

#define ALBATROSS_API_HAS_FIELD(api, field) \
  ((api) != 0 && (api)->struct_size >= \
      (unsigned int) (__builtin_offsetof(AlbatrossApi, field) + \
          sizeof(((AlbatrossApi *) 0)->field)))

#define ALBATROSS_API_HAS(api, field) ALBATROSS_API_HAS_FIELD(api, field)

/* 布局漂移防线:改了 AlbatrossApi 却没同步上面两个常数时,这里直接编译失败。
   (sizeof = 2 个 u32 + N 个指针,不含 padding;指针字段之间不会有填充。) */
#if defined(__cplusplus)
static_assert(sizeof(AlbatrossApi) ==
        sizeof(unsigned int) * 2 + ALBATROSS_API_TABLE_POINTER_FIELDS * sizeof(void *),
    "AlbatrossApi 布局变了:请同步更新 ALBATROSS_API_TABLE_POINTER_FIELDS 并 bump ALBATROSS_API_TABLE_VERSION");
#elif defined(__STDC_VERSION__) && __STDC_VERSION__ >= 201112L
_Static_assert(sizeof(AlbatrossApi) ==
        sizeof(unsigned int) * 2 + ALBATROSS_API_TABLE_POINTER_FIELDS * sizeof(void *),
    "AlbatrossApi 布局变了:请同步更新 ALBATROSS_API_TABLE_POINTER_FIELDS 并 bump ALBATROSS_API_TABLE_VERSION");
#endif

/* AlbatrossApiCheck 的返回码(可直接当 entry 的返回值;宿主机侧会看到
 * LOAD_LIB_INIT_ERR,并存进日志的具体原因)。 */
enum {
  ALB_API_OK = 0,
  ALB_API_ERR_NULL = 1,          /* api == NULL */
  ALB_API_ERR_VERSION = 2,       /* 宿主库的表版本低于 min_version */
  ALB_API_ERR_STRUCT_SIZE = 3,   /* 宿主库比本头文件旧:字段数不足,读尾部字段会崩 */
};

/* 插件 entry 开头的 ABI 自检:0 = 兼容可用,非 0 = 拒绝加载。
 *
 * 语义是"够不够"而不是"等不等":
 *   - 宿主库的表版本 < min_version          → ALB_API_ERR_VERSION
 *   - 宿主库 struct_size < 本头文件的 sizeof → ALB_API_ERR_STRUCT_SIZE(老库,必须拒绝)
 *   - 宿主库比本头文件新(之后又追加过字段)  → 通过(附录式扩展)
 *
 * 最常用写法(要求宿主库至少有本头文件的全部字段,最安全):
 *   int rc = AlbatrossApiCheck(api, ALBATROSS_API_TABLE_VERSION);
 *   if (rc) return rc;
 * 想兼容更老的库:min_version 传 1,并对超出老表范围的字段逐个 ALBATROSS_API_HAS_FIELD
 * 判断后再用(不要直接读尾部字段)。 */
#define ALB_API_INLINE static inline __attribute__((unused))
ALB_API_INLINE int AlbatrossApiCheck(const AlbatrossApi *api, unsigned int min_version) {
  if (api == 0)
    return ALB_API_ERR_NULL;
  if (api->abi_version < min_version)
    return ALB_API_ERR_VERSION;
  if (api->struct_size < (unsigned int) sizeof(AlbatrossApi))
    return ALB_API_ERR_STRUCT_SIZE;
  return ALB_API_OK;
}

/* 原生扩展 so / 插件的 API 表入口。两条通道共用这个签名：
 *
 *   1) 宿主显式加载扩展 so：RPC load_lib(path, symbol) dlopen 该 so 后调用
 *      entry(&albatross_api, server)；server 是注入侧 UnixRpcServer*，可配合
 *      api->register_api 注册动态 RPC（Prybar 桥就是这个用法）。
 *   2) Java 插件的 plugin_lib：插件 System.loadLibrary 成功后，框架按“已加载副本”
 *      （/proc/self/maps + ELF 解析，不二次 dlopen）找到该 so 并调用
 *      entry(&albatross_api, getDefaultServer())。入口符号默认
 *      "albatross_plugin_entry"（AlbatrossPlugin.nativeEntrySymbol 可改）；
 *      没有导出该符号 = 纯 Java 插件 / 只用 JNI 的 so，合法。
 *
 * entry 里必须先 AlbatrossApiCheck(api, ALBATROSS_API_TABLE_VERSION) 再读表；
 * 返回 0 表示接受，非 0 表示拒绝（load_lib 记 LOAD_LIB_INIT_ERR；plugin_lib 让
 * plugin.load 失败并打印宿主库版本/字段数）。
 *
 * 扩展 so / 插件 so 不需要（也不应该）链接 libalbatross_base：表里的函数指针就是
 * 全部可用 native API。注入链路里部署库名是随机的（lib<random>.so），按名字
 * dlopen/链接不可靠，见 doc/architecture/inject-and-rpc.md。 */
typedef int (*AlbatrossLibEntry)(const AlbatrossApi *api, void *server);

/* plugin_lib 分发（AlbatrossDispatchPluginLibEntry / Java
 * Albatross.dispatchPluginEntry）的返回码：
 *   OK         = entry 返回 0，或 so 没有导出入口（纯 Java 插件）
 *   NOT_LOADED = 已加载副本里找不到该 so（不算失败：插件可能只有 JNI 部分）
 *   ARG_ERR    = 参数为空
 *   <0         = entry 明确拒绝，绝对值是 entry 的返回码（如 ALB_API_ERR_VERSION） */
enum {
  ALB_PLUGIN_ENTRY_OK = 0,
  ALB_PLUGIN_ENTRY_NOT_LOADED = 1,
  ALB_PLUGIN_ENTRY_ARG_ERR = 2,
};

#ifdef __cplusplus
};
#endif
#endif //ALBATROSS_HOOK_ALBATROSS_H
