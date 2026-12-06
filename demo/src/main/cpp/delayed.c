//
// 延迟 hook 的 APK 测试靶子: 该库不在启动时加载, 由 NativeDelayedHookTest 通过
// System.loadLibrary 触发, 验证延迟 hook 在 dlopen 返回调用方之前完成安装。
//

static __attribute__((noinline)) int delayed_helper(int value) {
  return value * 2 + 3;
}

/* 目标函数体内有真实调用, 保证完整栈帧: 重定位器需要足够的序言指令数 */
__attribute__((visibility("default"), noinline))
int albatross_delayed_java_target(int value) {
  return delayed_helper(value) + 1;
}
