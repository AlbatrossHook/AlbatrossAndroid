#include "jni.h"
#include <dlfcn.h>
#include <link.h>

//
// 按偏移的延迟 hook 用例靶子(NativeDelayedOffsetTest 专用): 与 delayed.c 分开,
// 避免两个测试类互相提前加载对方的目标库。库自报目标函数的 ELF vaddr, 因此
// extractNativeLibs=false(so 从 apk 直载, maps 里只有 apk 路径, 符号查不到)时
// 用例依然能取到偏移并验证 hook 落在目标函数上。
//

static __attribute__((noinline)) int delayed_offset_helper(int value) {
  return value * 2 + 7;
}

__attribute__((visibility("default"), noinline))
int albatross_delayed_offset_target(int value) {
  return delayed_offset_helper(value) + 1;
}

struct TargetBiasProbe {
  unsigned long target;
  unsigned long bias;
};

static int find_target_bias(struct dl_phdr_info *info, size_t size, void *data) {
  (void) size;
  struct TargetBiasProbe *probe = (struct TargetBiasProbe *) data;
  for (int i = 0; i < info->dlpi_phnum; i++) {
    const ElfW(Phdr) *phdr = &info->dlpi_phdr[i];
    if (phdr->p_type != PT_LOAD)
      continue;
    unsigned long begin = (unsigned long) info->dlpi_addr + phdr->p_vaddr;
    if (probe->target >= begin && probe->target < begin + phdr->p_memsz) {
      probe->bias = (unsigned long) info->dlpi_addr;
      return 1;
    }
  }
  return 0;
}

/* dladdr 返回的基址在 16K 页设备上可能不是映射起点 */
/* 目标函数的 ELF vaddr: 基址必须取 dlpi_addr(dl_iterate_phdr 的 load bias) ——
 * 框架按 "dlpi_addr + vaddr" 换算地址。不能用 dladdr 的 dli_fbase: 在 16KB 页
 * 设备(Android 17 实测)上 4KB 对齐的 so 走 "16k:" 匿名重映射, dli_fbase 是匿名
 * 映射起点, 比 dlpi_addr 低 0x2000, 相减得到的 vaddr 会偏 0x2000, 偏移 hook 落到
 * 隔壁 rw 数据页被框架判 FAILED。 */
__attribute__((visibility("default")))
unsigned long albatross_delayed_offset_target_vaddr(void) {
  struct TargetBiasProbe probe = {(unsigned long) &albatross_delayed_offset_target, 0};
  dl_iterate_phdr(find_target_bias, &probe);
  if (probe.bias != 0)
    return probe.target - probe.bias;
  Dl_info info;
  if (dladdr((void *) &albatross_delayed_offset_target, &info) == 0 || info.dli_fbase == 0)
    return 0;
  return (unsigned long) &albatross_delayed_offset_target - (unsigned long) info.dli_fbase;
}

JNIEXPORT jlong JNICALL
Java_qing_albatross_demo_NativeDelayedOffsetTest_targetVaddr(JNIEnv *env, jclass clazz) {
  (void) env;
  (void) clazz;
  return (jlong) albatross_delayed_offset_target_vaddr();
}

/* 库内直连调用目标: 绕过符号查找, in-APK 打包下也能触发被 hook 的函数 */
JNIEXPORT jint JNICALL
Java_qing_albatross_demo_NativeDelayedOffsetTest_callTarget(JNIEnv *env, jclass clazz, jint v) {
  (void) env;
  (void) clazz;
  return albatross_delayed_offset_target(v);
}
