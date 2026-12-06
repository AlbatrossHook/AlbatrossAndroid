//
// Created by qing on 2024/6/22.
//
#include <dlfcn.h>
#include <fcntl.h>
#include <unistd.h>
#include <stdio.h>
#include "albatross.h"
#include "jni.h"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <sys/mman.h>
#include <stdint.h>
#include <errno.h>
#include <assert.h>
#include <sys/syscall.h>
#include <time.h>
#include <signal.h>
#include <setjmp.h>

// ========== Android NDK 补齐缺失宏 ==========
#ifndef MFD_CLOEXEC
#define MFD_CLOEXEC         0x0001U
#endif
#ifndef MFD_ALLOW_SEALING
#define MFD_ALLOW_SEALING   0x0002U
#endif
#ifndef MFD_EXEC
#define MFD_EXEC            0x0010U
#endif
#ifndef MFD_NOEXEC_SEAL
#define MFD_NOEXEC_SEAL     0x0020U
#endif


#ifdef __ANDROID__

#include <android/log.h>

#define LOG_TAG "MEMFD_EXEC_MULTI_ARCH"
#define LOGD(...) __android_log_print(ANDROID_LOG_DEBUG, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)
#else
#include <stdio.h>
#define LOGD(fmt, ...) printf("[D] " fmt "\n", ##__VA_ARGS__)
#define LOGE(fmt, ...) printf("[E] " fmt "\n", ##__VA_ARGS__)
#endif

// -------------------------- 待拷贝执行的测试函数（无依赖纯逻辑） --------------------------
// 注意：编译时关闭优化 -O0，防止编译器内联/重排导致长度不准
static int test_target_func(int a, int b) {
//  LOGD("===== Running copied function =====");
//  LOGD("Input a=%d, b=%d", a, b);
  return a + b;
}

// 获取函数占用字节长度（用下一个函数地址做边界）
static int dummy_bound_func(void) { return 0; }

// 封装标准memfd_create，NDK低版本没有库函数时自动走syscall兜底
static int android_memfd_create(const char *name, unsigned int flags) {
#if defined(__ANDROID__)
  return (int) syscall(__NR_memfd_create, name, flags);
#else
  // Linux PC 环境直接调用libc标准函数
    return memfd_create(name, flags);
#endif
}

void test_memfd_full_flow(void) {
  // 注意：Android 非ROOT无法使用MFD_EXEC + PROT_EXEC，这里先传0仅做数据共享测试
  const unsigned int memfd_flags = 0;
  int mfd = android_memfd_create("jit-code-cache", memfd_flags);
  if (mfd == -1) {
    mfd = errno;
    perror("memfd create fail");
    return;
  }
  assert(mfd > 0 && "memfd_create failed, check kernel version >=3.17");
  // 测试字符串，带上字符串结束符
  const char test_str[] = "Hello memfd_create, test write read mmap verify";
  const size_t data_len = strlen(test_str) + 1;

  // 必须先ftruncate分配空间，否则mmap访问会SIGBUS崩溃
//  int trunc_ret = ftruncate(mfd, data_len);
//  assert(trunc_ret == 0 && "ftruncate failed");

  // 标准库write写入
  ssize_t w_len = write(mfd, test_str, data_len);
  assert(w_len == (ssize_t) data_len && "write length mismatch");

  // lseek重置文件偏移到头部
  off_t off = lseek(mfd, 0, SEEK_SET);
  assert(off != (off_t) -1 && "lseek failed");

  // 标准read读取校验
  char buf_read[256] = {0};
  ssize_t r_len = read(mfd, buf_read, sizeof(buf_read) - 1);
  assert(r_len > 0 && "read return empty or error");
  assert(strcmp(buf_read, test_str) == 0 && "read data verify failed");

  // ====================== mmap 部分 ======================
  // 重要提醒 Android:
  // 1. 普通APP seccomp/SELinux 拦截 PROT_EXEC，会返回MAP_FAILED/EACCES
  // 2. 如需可执行映射：必须ROOT + setenforce 0 + 绕过seccomp
//  const int prot_flags = PROT_READ | PROT_WRITE;
  // 如需开启执行权限（仅特权环境）：PROT_READ | PROT_WRITE | PROT_EXEC
  const int prot_flags = PROT_READ | PROT_WRITE | PROT_EXEC;
  void *mmap_ptr = mmap(NULL, data_len, prot_flags, MAP_SHARED, mfd, 0);
  assert(mmap_ptr != MAP_FAILED && "mmap failed, check prot flags or SELinux");
  // mmap内存数据校验
  assert(strcmp((const char *) mmap_ptr, test_str) == 0 && "mmap data verify failed");

  // 通过mmap修改内存，验证MAP_SHARED共享生效
  ((char *) mmap_ptr)[0] = 'X';

  // 再次从fd读取验证修改同步
  lseek(mfd, 0, SEEK_SET);
  char tmp[256] = {0};
  ssize_t tmp_read_len = read(mfd, tmp, sizeof(tmp) - 1);
  assert(tmp_read_len > 0);
  assert(tmp[0] == 'X' && "mmap write not synced to memfd fd");


  // 1. 计算目标函数二进制指令长度
  uintptr_t func_start = (uintptr_t) test_target_func;
  uintptr_t func_end = (uintptr_t) dummy_bound_func;
  size_t code_len = func_end - func_start;

  if (code_len > 0) {
    memcpy(mmap_ptr, (void *) func_start, code_len);
// 强转函数指针调用拷贝后的代码
    typedef int (*FuncType)(int, int);
    FuncType copied_func = (FuncType) mmap_ptr;
    int mprot_ret = mprotect(mmap_ptr, code_len, PROT_READ | PROT_EXEC);
    __builtin___clear_cache(mmap_ptr, (char *)copied_func + code_len);
    int ret = copied_func(123, 456);
    assert(ret == (123 + 456));
  }
  // ====================== 资源按顺序释放 ======================
  // 1. 先解除mmap映射
  int munmap_ret = munmap(mmap_ptr, data_len);
  assert(munmap_ret == 0 && "munmap failed");

  // 2. 最后关闭memfd文件描述符
  int close_ret = close(mfd);
  assert(close_ret == 0 && "close memfd fd failed");
}

jint JNICALL JNI_OnLoad(JavaVM *vm, void *reserved) {
  JNIEnv *env = NULL;
  if ((*vm)->GetEnv(vm, (void **) &env, JNI_VERSION_1_6) != JNI_OK) {
    return -1;
  }
  return JNI_VERSION_1_6;
}

JNIEXPORT jboolean JNICALL
Java_qing_albatross_demo_OceanDemoActivity_registerOceanTracker(JNIEnv *env, jclass clazz,
                                                                jclass ocean) {
  int err_code = AlbatrossOceanInit(env, ocean);
  if (err_code)
    return JNI_FALSE;
  return JNI_TRUE;
}

static const char *getString() {
  printf("enlarge function body");
  return "demo";
}

int getInt(int v) {
  printf("enlarge function body");
  return v + 100;
}

JNIEXPORT jstring JNICALL
Java_qing_albatross_demo_AlbatrossDemoMainActivity_getString(JNIEnv *env, jclass clazz) {
  test_memfd_full_flow();
  return (*env)->NewStringUTF(env, getString());
}

/* 诊断环 dump（验证用）：base so 的通用 diag 导出，写到 Java 传入的缓存文件。
 * 只由 Activity 的 diag extra 触发，正常测试路径不调用。
 * 用 dlsym 而非直接引用：demo 允许与旧版 base so 一起构建（没有该导出时静默跳过）。 */
typedef int (*alb_diag_dump_fn)(int);

JNIEXPORT void JNICALL
Java_qing_albatross_demo_AlbatrossDemoMainActivity_nativeDiagDump(JNIEnv *env, jclass clazz,
    jstring path) {
  (void) clazz;
  if (path == NULL)
    return;
  const char *cpath = (*env)->GetStringUTFChars(env, path, NULL);
  if (cpath == NULL)
    return;
  int fd = open(cpath, O_CREAT | O_TRUNC | O_WRONLY, 0600);
  if (fd >= 0) {
    void *handle = dlopen("libalbatross_base.so", RTLD_NOW);
    alb_diag_dump_fn dump = handle != NULL
        ? (alb_diag_dump_fn) dlsym(handle, "alb_diag_dump_fd") : NULL;
    if (dump != NULL)
      dump(fd);
    close(fd);
  }
  (*env)->ReleaseStringUTFChars(env, path, cpath);
}


#if __aarch64__

// 页大小缓存
static size_t page_size = 0;

// 初始化页大小
static void init_page_size() {
  if (page_size == 0) {
    page_size = sysconf(_SC_PAGESIZE);
  }
}

// 地址页对齐（向下对齐）
static void* align_page_down(void* addr) {
  init_page_size();
  return (void*)((uintptr_t)addr & ~(page_size - 1));
}

// 地址页对齐（向上对齐）
static void* align_page_up(void* addr) {
  init_page_size();
  return (void*)(((uintptr_t)addr + page_size - 1) & ~(page_size - 1));
}

// 解析 /proc/self/maps 找到 libart.so 的可执行代码段
static int find_libart_text_segments(void***start_array, size_t** size_array, int* count) {
  FILE* maps = fopen("/proc/self/maps", "r");
  if (!maps) {
    fprintf(stderr, "无法打开 /proc/self/maps: %s\n", strerror(errno));
    return -1;
  }
  char line[512];
  *count = 0;
  void**starts = NULL;
  size_t* sizes = NULL;
  const char* target_lib = "libart.so";

  while (fgets(line, sizeof(line), maps)) {
    uintptr_t seg_start, seg_end;
    char perms[5];
    char path[256];

    // 解析 maps 行格式：地址范围 权限 偏移 设备 inode 路径
    if (sscanf(line, "%lx-%lx %4s %*x %*x:%*x %*d %255s",
               &seg_start, &seg_end, perms, path) < 3) {
      continue;
    }

    // 匹配 libart.so 且权限为 r-x（可读可执行）
    if (strstr(path, target_lib) && strcmp(perms, "r-xp") == 0) {
      // 扩展数组存储段信息
      starts = realloc(starts, (*count + 1) * sizeof(void*));
      sizes = realloc(sizes, (*count + 1) * sizeof(size_t));
      if (!starts || !sizes) {
        fprintf(stderr, "内存分配失败\n");
        fclose(maps);
        free(starts);
        free(sizes);
        return -1;
      }
      starts[*count] = (void*)seg_start;
      sizes[*count] = seg_end - seg_start;
      (*count)++;
      printf("找到 libart.so 代码段: 0x%lx-0x%lx (大小: %zu bytes)\n",
             seg_start, seg_end, sizes[*count - 1]);
    }
  }
  fclose(maps);
  *start_array = starts;
  *size_array = sizes;
  return (*count > 0) ? 0 : -1;
}

// 将内存段设置为仅可执行（--x）
static int set_segment_xonly(void* start, size_t size) {
  void* aligned_start = align_page_down(start);
  size_t aligned_size = (char*)align_page_up((char*)start + size) - (char*)aligned_start;

  // 保存原始权限（用于恢复，可选）
  // 注意：实际应用中可能需要先备份权限，此处简化处理

  // 修改权限为仅执行
  if (mprotect(aligned_start, aligned_size, PROT_EXEC) == -1) {
    fprintf(stderr, "mprotect 失败 (0x%lx, %zu): %s\n",
            (uintptr_t)aligned_start, aligned_size, strerror(errno));
    return -1;
  }

  // ARM64 必需的缓存同步
  __asm__ volatile(
      "dsb ish\n"    // 数据同步屏障
      "isb\n"        // 指令同步屏障
      : : : "memory"
      );

  // 验证权限修改结果
  FILE* maps = fopen("/proc/self/maps", "r");
  if (maps) {
    char line[512];
    uintptr_t target = (uintptr_t)start;
    while (fgets(line, sizeof(line), maps)) {
      uintptr_t seg_start, seg_end;
      char perms[5];
      if (sscanf(line, "%lx-%lx %4s", &seg_start, &seg_end, perms) == 3) {
        if (target >= seg_start && target < seg_end) {
          if (strcmp(perms, "--xp") == 0) {
            printf("权限修改成功: 0x%lx 现在为仅执行\n", target);
            fclose(maps);
            return 0;
          } else {
            fprintf(stderr, "权限修改异常: 预期 --xp，实际 %s\n", perms);
            fclose(maps);
            return -1;
          }
        }
      }
    }
    fclose(maps);
  }
  return 0;
}


int change_art() {
  void**seg_starts;
  size_t* seg_sizes;
  int seg_count;

  // 找到 libart.so 的所有可执行代码段
  if (find_libart_text_segments(&seg_starts, &seg_sizes, &seg_count) != 0) {
    fprintf(stderr, "未找到 libart.so 的可执行代码段\n");
    return 1;
  }

  // 逐个设置为仅可执行权限
  int result = 0;
  for (int i = 0; i < seg_count; i++) {
    printf("处理代码段 %d...\n", i);
    if (set_segment_xonly(seg_starts[i], seg_sizes[i]) != 0) {
      fprintf(stderr, "代码段 %d 处理失败\n", i);
      result = 1;
    }
  }

  // 释放资源
  free(seg_starts);
  free(seg_sizes);

  return result;
}
#endif


JNIEXPORT jint JNICALL
Java_qing_albatross_demo_NativeInstructionHookTest_getInt(JNIEnv *env, jclass clazz, jint i1,
                                                          jbyte b2, jlong l3) {

  return i1 * 10 + b2;
}

#include <pthread.h>

struct Args {
    jint i1;
    jbyte b2;
    jlong l3
};

static void *native_thread(void *d) {
  struct Args *args = (struct Args *) d;
  jint result = Java_qing_albatross_demo_NativeInstructionHookTest_getInt(0, 0, args->i1, args->b2,
                                                                          args->l3);
  return (void *) result;
}

JNIEXPORT jint JNICALL
Java_qing_albatross_demo_NativeInstructionHookTest_getIntNativeThread(JNIEnv *env, jclass clazz,
                                                                      jint i1, jbyte b2, jlong l3) {
  pthread_t t;
  struct Args args = {i1, b2, l3};
  pthread_create(&t, 0, native_thread, &args);
  void *result;
  pthread_join(t, &result);
  return (jint) result;
}


JNIEXPORT jint JNICALL
Java_qing_albatross_demo_AlbatrossDemoMainActivity_getInt(JNIEnv *env, jclass clazz, jint i) {
#if __aarch64__
  change_art();
#endif
  return getInt(i);
}

JNIEXPORT jint JNICALL
Java_qing_albatross_demo_NativeHookTest_getInt(JNIEnv *env, jclass clazz, jint v) {
  // C 层直调 getInt, 用于验证 FuncHook 对符号地址的替换
  return getInt(v);
}

JNIEXPORT jlong JNICALL
Java_qing_albatross_demo_NativeTraceTriggerTest_targetAddress(JNIEnv *env, jclass clazz) {
  // 供 run_native_trace_smoke.py 取靶函数运行时地址(绕开进程内符号解析的
  // 命名空间限制), 本身不做任何 hook
  return (jlong) (intptr_t) Java_qing_albatross_demo_NativeHookTest_getInt;
}

/*
 * 内置 native trace 冒烟的访存靶子: 目标函数体必须真有显式访存, 默认 trace 的
 * mem 行(读/写字节)才有内容可断言。getInt 只会走寄存器运算 + printf 调用
 * (字符串地址是 lea/adrp, libc 内的访存被系统库过滤), 整条路径没有本模块的
 * 访存指令, 所以单独留这个读写全局缓冲的小函数, 且导出(供 dladdr 命名)。
 */
static volatile long g_trace_mem_probe[8];

__attribute__((visibility ("default"))) int trace_mem_touch(int seed) {
  g_trace_mem_probe[0] = seed; // 写: mem W 行
  int v = getInt(seed); // 一次调用: 窗口里出 CALL 行(冒烟的 CALL 断言)
  return v + (int) g_trace_mem_probe[1]; // 读: mem R 行
}

JNIEXPORT jlong JNICALL
Java_qing_albatross_demo_NativeTraceTriggerTest_traceMemTarget(JNIEnv *env, jclass clazz) {
  return (jlong) (intptr_t) trace_mem_touch;
}

JNIEXPORT jint JNICALL
Java_qing_albatross_demo_NativeTraceTriggerTest_traceMemTouch(JNIEnv *env, jclass clazz,
                                                             jint seed) {
  return trace_mem_touch(seed);
}


// ---- FuncHook 扩展用例的目标函数(均经 C 直调经过 hook 点) ----

// long 在 32 位 ABI 上是 32 位, 用 int64_t 保证 64 位参数/返回语义
static int64_t g_addlong_args[2];

int64_t addLong(int64_t a, int64_t b) {
  g_addlong_args[0] = a;
  g_addlong_args[1] = b;
  return a * 1000000L + b;
}

JNIEXPORT jlong JNICALL
Java_qing_albatross_demo_NativeHookTest_getAddLongArg(JNIEnv *env, jclass clazz, jint idx) {
  if (idx < 0 || idx > 1)
    return -1;
  return g_addlong_args[idx];
}

static char greet_buf[128];

const char *greet(const char *name) {
  snprintf(greet_buf, sizeof(greet_buf), "hi %s", name);
  return greet_buf;
}

static int g_sum10_args[10];

int sum10(int a1, int a2, int a3, int a4, int a5, int a6, int a7, int a8, int a9, int a10) {
  g_sum10_args[0] = a1;
  g_sum10_args[1] = a2;
  g_sum10_args[2] = a3;
  g_sum10_args[3] = a4;
  g_sum10_args[4] = a5;
  g_sum10_args[5] = a6;
  g_sum10_args[6] = a7;
  g_sum10_args[7] = a8;
  g_sum10_args[8] = a9;
  g_sum10_args[9] = a10;
  return a1 + a2 + a3 + a4 + a5 + a6 + a7 + a8 + a9 + a10;
}

JNIEXPORT jint JNICALL
Java_qing_albatross_demo_NativeHookTest_getSum10Arg(JNIEnv *env, jclass clazz, jint idx) {
  if (idx < 0 || idx >= 10)
    return -1;
  return g_sum10_args[idx];
}

static int g_counter = 0;

void bump(int delta) {
  g_counter += delta;
}

int getCounter() {
  return g_counter;
}

int twice(int v) {
  return v * 2;
}

JNIEXPORT jlong JNICALL
Java_qing_albatross_demo_NativeHookTest_addLong(JNIEnv *env, jclass clazz, jlong a, jlong b) {
  return addLong(a, b);
}
JNIEXPORT jstring JNICALL
Java_qing_albatross_demo_NativeHookTest_greet(JNIEnv *env, jclass clazz, jstring name) {
  const char *n = (*env)->GetStringUTFChars(env, name, NULL);
  const char *r = greet(n);
  (*env)->ReleaseStringUTFChars(env, name, n);
  return (*env)->NewStringUTF(env, r);
}

JNIEXPORT jint JNICALL
Java_qing_albatross_demo_NativeHookTest_sum10(JNIEnv *env, jclass clazz, jint a1, jint a2,
                                              jint a3, jint a4, jint a5, jint a6, jint a7,
                                              jint a8, jint a9, jint a10) {
  return sum10(a1, a2, a3, a4, a5, a6, a7, a8, a9, a10);
}

JNIEXPORT void JNICALL
Java_qing_albatross_demo_NativeHookTest_bump(JNIEnv *env, jclass clazz, jint delta) {
  bump(delta);
}

JNIEXPORT jint JNICALL
Java_qing_albatross_demo_NativeHookTest_getCounter(JNIEnv *env, jclass clazz) {
  return getCounter();
}

JNIEXPORT jint JNICALL
Java_qing_albatross_demo_NativeHookTest_twice(JNIEnv *env, jclass clazz, jint v) {
  return twice(v);
}

char *getTestString(char buf[], const char *in) {
  sprintf(buf, "%s:test", in);
  return buf;
}

JNIEXPORT jstring JNICALL
Java_qing_albatross_demo_NativeInstructionHookTest_getString(JNIEnv *env, jclass clazz, jstring a) {
  const char *in = (*env)->GetStringUTFChars(env, a, NULL);
  char temp[128];
  char *output = getTestString(temp, in);
  (*env)->ReleaseStringUTFChars(env, a, in);
  return (*env)->NewStringUTF(env, output);
}


#include <media/NdkMediaDrm.h>
#include <sys/stat.h>

JNIEXPORT jbyteArray JNICALL
Java_qing_albatross_demo_AlbatrossDemoMainActivity_getDrm(JNIEnv *env, jobject thiz) {
  const uint8_t uuid[] = {0xed, 0xef, 0x8b, 0xa9, 0x79, 0xd6, 0x4a, 0xce,
                          0xa3, 0xc8, 0x27, 0xdc, 0xd5, 0x1d, 0x21, 0xed
  };
  AMediaDrm *mediaDrm = AMediaDrm_createByUUID(uuid);
// 获取 deviceUniqueId
  AMediaDrmByteArray aMediaDrmByteArray;
  media_status_t status = AMediaDrm_getPropertyByteArray(mediaDrm, PROPERTY_DEVICE_UNIQUE_ID,
                                                         &aMediaDrmByteArray);
  jbyteArray result;
  if (status == AMEDIA_OK) {
    result = (*env)->NewByteArray(env, aMediaDrmByteArray.length);
    if (result)
      (*env)->SetByteArrayRegion(env, result, 0, aMediaDrmByteArray.length, aMediaDrmByteArray.ptr);
  }
  AMediaDrm_release(mediaDrm);
  return result;
}


/* 与 Java 侧 `native String registerAlbatrossLib(Class<?>, int)` 对齐：先比 Java
 * 期望的 native 版本与 so 的 AlbatrossGetVersion()，返回错误文案（NULL=成功）。
 * 同步 4620824 把 core.cpp 换成 entry.c 时丢了这段（退回 jboolean 两参形态）：
 * JNI 会把 JNI_TRUE(0x1) 当对象引用解引用 ⇒ GenericJniMethodEnd SIGSEGV@0
 * （2026-11-25 apk-open 两机 no RUN_TEST list 的根因）。 */
JNIEXPORT jstring JNICALL
Java_qing_albatross_demo_AlbatrossDemoMainActivity_registerAlbatrossLib(JNIEnv *env, jclass clazz,
                                                                        jclass albatross,
                                                                        jint version) {
  int current_version = AlbatrossGetVersion();
  if (current_version != (int) version)
    return (*env)->NewStringUTF(env, "native库过时，请从github下载最新的so库");
  if (AlbatrossAndroidInit(env, albatross))
    return (*env)->NewStringUTF(env, "初始化失败，请拉取最新的代码");
  return NULL;
}

JNIEXPORT void JNICALL
Java_qing_albatross_demo_HookShortTest_00024A_n(JNIEnv *env, jobject thiz, jstring a) {
  sleep(1);
  jclass c = (*env)->GetObjectClass(env, thiz);
  const char *s = (*env)->GetStringUTFChars(env, a, 0);
  jmethodID m = (*env)->GetStaticMethodID(env, c, "a", "()I");
  (*env)->CallStaticIntMethod(env, c, m);
  (*env)->ReleaseStringUTFChars(env, a, s);
}

JNIEXPORT jstring JNICALL
Java_qing_albatross_demo_PropertyTest_getProperty(JNIEnv *env, jclass clazz, jstring prop) {
  const char *s = (*env)->GetStringUTFChars(env, prop, 0);
  char temp[128];
  int len = __system_property_get(s, temp);
  (*env)->ReleaseStringUTFChars(env, prop, s);
  if (len > 0) {
    return (*env)->NewStringUTF(env, temp);
  }
  return NULL;
}

JNIEXPORT jint JNICALL
Java_qing_albatross_demo_BackupProxyTest_backupGreet(JNIEnv *env, jclass clazz, jint v) {
  (void) env;
  (void) clazz;
  return v + 1000;
}

/* ---------------------------------------------------------------------------
 * SuspendAllStuckTest 的"卡住 mutator lock"线程（测试专用）。
 *
 * Java 侧把 spinMs 声明成 @dalvik.annotation.optimization.FastNative：ART 的 JNI
 * trampoline 对 @FastNative 跳过 artJniMethodStart() 的
 * TransitionFromRunnableToSuspended(kNative)，线程在整个调用期间保持 kRunnable
 * （持 mutator lock shared）且不跑 checkpoint —— 正是机队 SuspendAll FATAL 的现场
 * 条件。普通 native 会 transition 到 kNative 并释放共享锁，复现不了，不要改。
 *
 * holdLongNative：把本线程登记为框架的"长 native 段"（post-fix 门控用）。符号是
 * 弱引用：pre-fix 的框架没有它，解析为 NULL 时退化成不登记（矩阵仍是纯 pre-fix
 * 行为）；这样同一个 APK 可以同时跑 pre-fix / post-fix 两轮。
 * ------------------------------------------------------------------------- */
extern int alb_stw_diag_hold_long_native(int hold) __attribute__((weak));
extern int alb_stw_diag_gate_active(void) __attribute__((weak));

static volatile int alb_suspend_spin_active = 0;
static volatile int alb_suspend_spin_stop = 0;

JNIEXPORT void JNICALL
Java_qing_albatross_demo_SuspendAllStuckTest_spinMs(JNIEnv *env, jclass clazz, jint ms,
                                                    jboolean holdLongNative) {
  (void) env;
  (void) clazz;
  __atomic_store_n(&alb_suspend_spin_stop, 0, __ATOMIC_RELEASE);
  if (holdLongNative && alb_stw_diag_hold_long_native)
    alb_stw_diag_hold_long_native(1);
  __atomic_store_n(&alb_suspend_spin_active, 1, __ATOMIC_RELEASE);
  struct timespec start, now;
  clock_gettime(CLOCK_MONOTONIC, &start);
  for (;;) {
    if (__atomic_load_n(&alb_suspend_spin_stop, __ATOMIC_ACQUIRE))
      break;
    clock_gettime(CLOCK_MONOTONIC, &now);
    long long elapsed_ms = (long long) (now.tv_sec - start.tv_sec) * 1000LL
        + (long long) (now.tv_nsec - start.tv_nsec) / 1000000LL;
    if (elapsed_ms >= ms)
      break;
    /* 纯用户态自旋：不调 JNI、不碰 ART（否则会被当作 safepoint 让出共享锁）。 */
    __asm__ __volatile__("" ::: "memory");
  }
  __atomic_store_n(&alb_suspend_spin_active, 0, __ATOMIC_RELEASE);
  if (holdLongNative && alb_stw_diag_hold_long_native)
    alb_stw_diag_hold_long_native(0);
}

JNIEXPORT jboolean JNICALL
Java_qing_albatross_demo_SuspendAllStuckTest_spinActive(JNIEnv *env, jclass clazz) {
  (void) env;
  (void) clazz;
  return __atomic_load_n(&alb_suspend_spin_active, __ATOMIC_ACQUIRE) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_qing_albatross_demo_SuspendAllStuckTest_stopSpin(JNIEnv *env, jclass clazz) {
  (void) env;
  (void) clazz;
  __atomic_store_n(&alb_suspend_spin_stop, 1, __ATOMIC_RELEASE);
}

JNIEXPORT jboolean JNICALL
Java_qing_albatross_demo_SuspendAllStuckTest_gateSupported(JNIEnv *env, jclass clazz) {
  (void) env;
  (void) clazz;
  /* 门控钩子是否存在：旧库/陈旧 APK 里没有这个符号时，默认套件不要跑本用例
   * （否则会 FATAL）；显式 suspendcase 属性选择时仍然跑（pre-fix 矩阵需要）。 */
  return alb_stw_diag_hold_long_native != NULL ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_qing_albatross_demo_SuspendAllStuckTest_gateActive(JNIEnv *env, jclass clazz) {
  (void) env;
  (void) clazz;
  if (alb_stw_diag_gate_active == NULL)
    return JNI_FALSE;
  return alb_stw_diag_gate_active() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jstring JNICALL
Java_qing_albatross_demo_SuspendAllStuckTest_getProp(JNIEnv *env, jclass clazz, jstring prop) {
  (void) clazz;
  const char *s = (*env)->GetStringUTFChars(env, prop, 0);
  char temp[128];
  int len = __system_property_get(s, temp);
  (*env)->ReleaseStringUTFChars(env, prop, s);
  if (len > 0) {
    return (*env)->NewStringUTF(env, temp);
  }
  return NULL;
}

JNIEXPORT void JNICALL
Java_qing_albatross_demo_NativeBackupTest_writeTest(JNIEnv *env, jclass clazz, jstring path) {
  const char *s = (*env)->GetStringUTFChars(env, path, 0);
  int fd = open(s, O_CREAT | O_TRUNC | O_WRONLY, 0644);
  if (fd > 0) {
    close(fd);
  } else {
    int e = errno;
    printf("err :%d\n", e);
  }
  (*env)->ReleaseStringUTFChars(env, path, s);
}


JNIEXPORT jboolean JNICALL
Java_qing_albatross_demo_AlbatrossDemoMainActivity_checkLibArtInject(JNIEnv *env, jclass clazz) {
  (void) env;
  (void) clazz;

  /*
   * The executable part of libart is file-backed.  A hook which patches the
   * library in memory changes those bytes, while the bytes in the mapped file
   * remain unchanged.  Compare each executable mapping at its maps file offset
   * instead of assuming a particular /apex path or load address.
   */
  FILE *maps = fopen("/proc/self/maps", "r");
  if (maps == NULL) {
    LOGE("cannot open /proc/self/maps: %s", strerror(errno));
    return JNI_FALSE;
  }

  int art_fd = -1;
  int memory_fd = -1;
  bool found_art = false;
  bool injected = false;
  bool comparison_error = false;
  char line[1024];
  unsigned char disk_bytes[4096];
  unsigned char memory_bytes_buffer[4096];

  while (fgets(line, sizeof(line), maps) != NULL) {
    unsigned long long map_start = 0;
    unsigned long long map_end = 0;
    unsigned long long map_offset = 0;
    char permissions[5] = {0};
    char path[512] = {0};

    /* The final field is absent for anonymous mappings. */
    if (sscanf(line, "%llx-%llx %4s %llx %*s %*s %511[^\n]",
               &map_start, &map_end, permissions, &map_offset, path) != 5) {
      continue;
    }

    if (permissions[2] != 'x' || map_end <= map_start) {
      continue;
    }

    char *name = strrchr(path, '/');
    name = name == NULL ? path : name + 1;
    if (strncmp(name, "libart.so", 9) != 0 ||
        (name[9] != '\0' && name[9] != ' ')) {
      continue;
    }

    /* A replaced library can be shown with a trailing " (deleted)" marker. */
    char *deleted = strstr(path, " (deleted)");
    if (deleted != NULL) {
      *deleted = '\0';
    }

    found_art = true;
    if (art_fd < 0) {
      art_fd = open(path, O_RDONLY | O_CLOEXEC);
      if (art_fd < 0) {
        LOGE("cannot open mapped libart.so %s: %s", path, strerror(errno));
        comparison_error = true;
        break;
      }
    }

    struct stat file_stat;
    if (fstat(art_fd, &file_stat) != 0 || file_stat.st_size < 0) {
      LOGE("cannot stat mapped libart.so: %s", strerror(errno));
      comparison_error = true;
      break;
    }

    unsigned long long file_size = (unsigned long long) file_stat.st_size;
    unsigned long long mapping_size = map_end - map_start;
    if (map_offset >= file_size) {
      /* The zero-filled tail of a PT_LOAD has no file bytes to compare. */
      continue;
    }
    unsigned long long comparable_size = file_size - map_offset;
    if (comparable_size > mapping_size) {
      comparable_size = mapping_size;
    }

    for (unsigned long long position = 0; position < comparable_size;) {
      unsigned long long remaining = comparable_size - position;
      size_t chunk_size = remaining > sizeof(disk_bytes)
                          ? sizeof(disk_bytes) : (size_t) remaining;
      off_t file_position = (off_t) (map_offset + position);
      ssize_t bytes_read = pread(art_fd, disk_bytes, chunk_size, file_position);
      if (bytes_read != (ssize_t) chunk_size) {
        LOGE("cannot read mapped libart.so at offset 0x%llx: %s",
             map_offset + position, bytes_read < 0 ? strerror(errno) : "short read");
        comparison_error = true;
        break;
      }

      const unsigned char *memory_bytes = NULL;
      if (permissions[0] == 'r') {
        memory_bytes = (const unsigned char *) (uintptr_t) (map_start + position);
      } else {
        /* Some Android builds expose system code as execute-only. */
        if (memory_fd < 0) {
          memory_fd = open("/proc/self/mem", O_RDONLY | O_CLOEXEC);
        }
        if (memory_fd < 0) {
          LOGE("cannot open /proc/self/mem for execute-only libart.so: %s",
               strerror(errno));
          comparison_error = true;
          break;
        }
        ssize_t memory_read = pread(memory_fd, memory_bytes_buffer, chunk_size,
                                    (off_t) (map_start + position));
        if (memory_read != (ssize_t) chunk_size) {
          LOGE("cannot read execute-only libart.so at address 0x%llx: %s",
               map_start + position,
               memory_read < 0 ? strerror(errno) : "short read");
          comparison_error = true;
          break;
        }
        memory_bytes = memory_bytes_buffer;
      }
      for (int i = 0; i < chunk_size; i++) {
        if (memory_bytes[i] != disk_bytes[i]) {
          void *pVoid = (void *) (map_start + position + i);
          LOGE("libart.so executable mapping differs from disk at %p (%s)",
               pVoid, path);
          injected = true;
          break;
        }
      }
      if (injected)
        break;
      if (memcmp(memory_bytes, disk_bytes, chunk_size) != 0) {
        LOGE("libart.so executable mapping differs from disk at %p (%s) check by memcmp",
             (void*)(map_start + position), path);
        injected = true;
        break;
      }

      position += chunk_size;
    }
    if (injected || comparison_error) {
      break;
    }
  }

  if (art_fd >= 0) {
    close(art_fd);
  }
  if (memory_fd >= 0) {
    close(memory_fd);
  }
  fclose(maps);

  if (!found_art) {
    LOGE("libart.so executable mapping not found");
  }
  if (comparison_error) {
    return JNI_FALSE;
  }
  if(!injected){
    LOGE("libart.so not inject");
  }
  return injected ? JNI_TRUE : JNI_FALSE;
}

// ---- StalkerTest 追踪目标: 三级纯 C 调用链 ----

static int stalker_inner(int n) { return n * 10 + 1; }

static int stalker_mid(int n) { return stalker_inner(n) + stalker_inner(n + 1); }

static int stalker_target_impl(int n) {
  int a = stalker_mid(n);
  int b = stalker_inner(n - 1);
  return a - b;
}

JNIEXPORT jint JNICALL
Java_qing_albatross_demo_StalkerTest_targetFunction(JNIEnv *env, jclass clazz, jint n) {
  return stalker_target_impl(n);
}

JNIEXPORT jlong JNICALL
Java_qing_albatross_demo_StalkerTest_targetAddress(JNIEnv *env, jclass clazz) {
  // arm32 必须保留 thumb 位(函数指针带 1): followFunction -> AlbatrossHookInstrument
  // 只按地址位 0 判指令集, 剥位会被当 ARM 函数装桩 —— Thumb 字节按 ARM 解码执行,
  // 乱执行流以 ARM 态落进未对齐地址即 SIGILL(ARMv7).
  return (jlong) (uintptr_t) &stalker_target_impl;
}

JNIEXPORT jlong JNICALL
Java_qing_albatross_demo_StalkerTest_innerAddress(JNIEnv *env, jclass clazz) {
  // arm32 保留 thumb 位: 事件 target/iterator.address 均按带位口径输出
  return (jlong) (uintptr_t) &stalker_inner;
}

// ---- 跨线程 follow 用例: 纯 native 线程跑目标函数 ----
// 目标线程用纯自旋同步而非 futex: 线程会被 ptrace 劫持注入 infect thunk,
// 挂在 futex 上时劫持后恢复容易死锁, 自旋则可安全恢复

static pthread_t stalker_target_thread;
static volatile pid_t stalker_target_tid;
static volatile int stalker_target_go;
static volatile int stalker_target_result;

static void *stalker_thread_main(void *arg) {
  (void) arg;
  stalker_target_tid = gettid();
  __sync_synchronize();
  while (!stalker_target_go)
    sched_yield();
  __sync_synchronize();
  stalker_target_result = stalker_target_impl(5);
  __sync_synchronize();
  return NULL;
}

JNIEXPORT jlong JNICALL
Java_qing_albatross_demo_StalkerTest_startTargetThread(JNIEnv *env, jclass clazz) {
  (void) env;
  (void) clazz;
  stalker_target_tid = 0;
  stalker_target_go = 0;
  stalker_target_result = 0;
  pthread_create(&stalker_target_thread, NULL, stalker_thread_main, NULL);
  while (stalker_target_tid == 0)
    sched_yield();
  return (jlong) stalker_target_tid;
}

JNIEXPORT void JNICALL
Java_qing_albatross_demo_StalkerTest_releaseTargetThread(JNIEnv *env, jclass clazz) {
  (void) env;
  (void) clazz;
  stalker_target_go = 1;
  __sync_synchronize();
}

JNIEXPORT jint JNICALL
Java_qing_albatross_demo_StalkerTest_joinTargetThread(JNIEnv *env, jclass clazz) {
  (void) env;
  (void) clazz;
  pthread_join(stalker_target_thread, NULL);
  return stalker_target_result;
}

// ---- StalkerTest 用例 6: 递归目标函数(验证深度计数不破坏递归) ----

static int stalker_fib(int n) {
  if (n < 2)
    return n;
  return stalker_fib(n - 1) + stalker_fib(n - 2);
}

JNIEXPORT jint JNICALL
Java_qing_albatross_demo_StalkerTest_fib(JNIEnv *env, jclass clazz, jint n) {
  return stalker_fib(n);
}

JNIEXPORT jlong JNICALL
Java_qing_albatross_demo_StalkerTest_fibAddress(JNIEnv *env, jclass clazz) {
  return (jlong) (uintptr_t) &stalker_fib;
}

// ---- NativeBackupTest 对照层: 纯 JNI 直调(不经 backup), C 内完成 open/write/read 往返 ----

JNIEXPORT jstring JNICALL
Java_qing_albatross_demo_NativeBackupTest_roundTrip(JNIEnv *env, jclass clazz,
                                                    jstring path, jstring content) {
  (void) clazz;
  const char *p = (*env)->GetStringUTFChars(env, path, 0);
  const char *c = (*env)->GetStringUTFChars(env, content, 0);
  size_t len = strlen(c);
  char buf[512];
  if (len >= sizeof(buf)) {
    (*env)->ReleaseStringUTFChars(env, path, p);
    (*env)->ReleaseStringUTFChars(env, content, c);
    return (*env)->NewStringUTF(env, "");
  }
  int fd = open(p, O_CREAT | O_TRUNC | O_WRONLY, 0644);
  if (fd < 0) {
    (*env)->ReleaseStringUTFChars(env, path, p);
    (*env)->ReleaseStringUTFChars(env, content, c);
    return NULL;
  }
  ssize_t w = write(fd, c, len);
  close(fd);
  fd = open(p, O_RDONLY, 0);
  if (fd < 0) {
    (*env)->ReleaseStringUTFChars(env, path, p);
    (*env)->ReleaseStringUTFChars(env, content, c);
    return NULL;
  }
  ssize_t r = read(fd, buf, sizeof(buf) - 1);
  close(fd);
  (*env)->ReleaseStringUTFChars(env, path, p);
  (*env)->ReleaseStringUTFChars(env, content, c);
  if (w != (ssize_t) len || r != w) {
    return (*env)->NewStringUTF(env, "");
  }
  buf[r] = '\0';
  return (*env)->NewStringUTF(env, buf);
}

// ---- backup 纯函数对照层的 C 目标(经 dlsym 备份调用) ----

int abs_impl(int v); // libc abs 由动态解析, 不在此定义

JNIEXPORT jint JNICALL
Java_qing_albatross_demo_NativeBackupTest_absDirect(JNIEnv *env, jclass clazz, jint v) {
  (void) env;
  (void) clazz;
  return v < 0 ? -v : v;
}

// ---- NativeBackupTest 诊断: 同进程 C 直调 strlen 与 dlsym 地址对照 ----

JNIEXPORT jlong JNICALL
Java_qing_albatross_demo_NativeBackupTest_strlenDirect(JNIEnv *env, jclass clazz, jstring s) {
  (void) clazz;
  const char *c = (*env)->GetStringUTFChars(env, s, 0);
  jlong r = (jlong) strlen(c);
  void *sym = dlsym(RTLD_DEFAULT, "strlen");
  (*env)->ReleaseStringUTFChars(env, s, c);
  __android_log_print(ANDROID_LOG_INFO, "albatross",
      "DIAG strlenDirect ret=%lld dlsym=%p", (long long) r, sym);
  return r;
}

// ---- CModuleTest: 供 CModule 编译出的 C 代码 hook/调用的目标 ----

// noinline: 防止被 JNI 包装内联后 hook 点消失
__attribute__((noinline)) int cmodule_target_double(int v) {
    return v * 2;
}

__attribute__((noinline)) int cmodule_injected_mul(int a, int b) {
    return a * b;
}

// ---- 追踪窗口用例(StalkerTimeoutTest): 长跑目标 ----
// 循环足够长: 插桩执行下远超超时窗口, 超时/上限一定在函数执行期间触发

__attribute__((noinline)) static int stalker_long_helper(int x) { return x + 1; }

__attribute__((noinline)) static int stalker_long_impl(int loops) {
  int sum = 0;
  for (int i = 0; i < loops; i++)
    sum += stalker_long_helper(i);
  return sum;
}

JNIEXPORT jint JNICALL
Java_qing_albatross_demo_StalkerTimeoutTest_longFunction(JNIEnv *env, jclass clazz, jint loops) {
  (void) env;
  (void) clazz;
  return stalker_long_impl(loops);
}

JNIEXPORT jlong JNICALL
Java_qing_albatross_demo_StalkerTimeoutTest_longAddress(JNIEnv *env, jclass clazz) {
  (void) env;
  (void) clazz;
  /* arm32 必须保留 thumb 位(函数指针带 1): followFunction -> AlbatrossHookInstrument
   * 只按地址位 0 判指令集, 剥位会把 Thumb 函数按 ARM 装桩(入口写 ARM 的
   * `ldr pc,[pc,#-4]`), Thumb 态执行到入口即 SIGILL。坑见
   * thumb 位剥落后目标会按 ARM 态执行，SIGILL。 */
  return (jlong) (uintptr_t) &stalker_long_impl;
}

// ---- Prybar 卡死兜底用例: VM 里跑很久的目标(客户端超时 -> PrybarTraceHang -> recover) ----
// 原生只要毫秒级, 但 VCPU 逐指令解释下 loops 次迭代会跑到秒级/更久

__attribute__((noinline)) int prybar_slow_impl(int loops) {
  int sum = 0;
  for (int i = 0; i < loops; i++)
    sum += (i ^ (sum >> 3)) & 0xffff;
  return sum;
}

JNIEXPORT jint JNICALL
Java_qing_albatross_demo_CModuleTest_nativeTarget(JNIEnv *env, jclass clazz, jint v) {
    (void) env;
    (void) clazz;
    return cmodule_target_double(v);
}

JNIEXPORT jlong JNICALL
Java_qing_albatross_demo_CModuleTest_nativeTargetAddress(JNIEnv *env, jclass clazz) {
    (void) env;
    (void) clazz;
    return (jlong) (uintptr_t) cmodule_target_double;
}

JNIEXPORT jlong JNICALL
Java_qing_albatross_demo_CModuleTest_injectedMulAddress(JNIEnv *env, jclass clazz) {
    (void) env;
    (void) clazz;
    return (jlong) (uintptr_t) cmodule_injected_mul;
}

// ---- StaticBackupRecursionTest: 挡住类可见化 checkpoint 的 native 自旋 ----
// 类初始化结束时 ART 用 RunCheckpoint 把 kInitialized 推到 kVisiblyInitialized，并
// 在最后一步跑 FixupStaticTrampolines。处于 JNI native 态的线程不执行 checkpoint，
// 所以这个自旋会把"已初始化但还没可见化"的窗口撑住，供 hook 安装在窗口内发生。
JNIEXPORT void JNICALL
Java_qing_albatross_demo_StaticBackupRecursionTest_spinNative(JNIEnv *env, jclass clazz, jint ms) {
  (void) env;
  (void) clazz;
  struct timespec start, now;
  clock_gettime(CLOCK_MONOTONIC, &start);
  do {
    clock_gettime(CLOCK_MONOTONIC, &now);
  } while ((now.tv_sec - start.tv_sec) * 1000L + (now.tv_nsec - start.tv_nsec) / 1000000L < ms);
}

// ---- JitInvalidateTest: 本进程能否读通用定时器频率(CNTFRQ) ----
// A14(API 34) 的 art::Trace::Start → InitializeTimestampCounters 在 arm32 上裸执行
// `mrc p15, 0, r0, c14, c0, 0` 读 CNTFRQ, 而该指令在 AArch32 EL0 上是 UNDEFINED(部分内核
// 只对 32 位进程关掉用户态访问, 64 位进程的 `mrs cntfrq_el0` 照常) —— 于是任何 32 位进程
// 一调 Debug.startMethodTracing 就在 libart 里 SIGILL(ILL_ILLOPC) 拖崩, Java 侧拦不住。
// AOSP b/289178149 记录的就是这件事, A15 起 arm32 才改成 clock_gettime 兜底; A13 的
// trace.cc 没有这条路径。用例在启动跟踪前用本探针判定并 skip。
// A14 arm32 上 cntfrq 读取会 SIGILL，探测后规避
#if defined(__arm__)
static sigjmp_buf g_cntfrq_probe_jmp;
static volatile sig_atomic_t g_cntfrq_probe_trapped;

static void cntfrq_probe_sigill(int sig, siginfo_t *info, void *context) {
  (void) sig;
  (void) info;
  (void) context;
  g_cntfrq_probe_trapped = 1;
  siglongjmp(g_cntfrq_probe_jmp, 1);
}
#endif

JNIEXPORT jboolean JNICALL
Java_qing_albatross_demo_JitInvalidateTest_timestampCounterReadable(JNIEnv *env, jclass clazz) {
  (void) env;
  (void) clazz;
#if defined(__arm__)
  struct sigaction probe, previous;
  unsigned int frequency = 0;
  memset(&probe, 0, sizeof(probe));
  probe.sa_sigaction = cntfrq_probe_sigill;
  probe.sa_flags = SA_SIGINFO;
  sigemptyset(&probe.sa_mask);
  if (sigaction(SIGILL, &probe, &previous) != 0) {
    return JNI_FALSE;
  }
  g_cntfrq_probe_trapped = 0;
  if (sigsetjmp(g_cntfrq_probe_jmp, 1) == 0) {
    __asm__ __volatile__("mrc p15, 0, %0, c14, c0, 0" : "=r"(frequency));
  }
  sigaction(SIGILL, &previous, NULL);
  (void) frequency;
  return g_cntfrq_probe_trapped ? JNI_FALSE : JNI_TRUE;
#else
  /* AArch64 的 mrs cntfrq_el0 / x86 的 rdtsc 都只在 EL0 可用范围内 */
  return JNI_TRUE;
#endif
}
