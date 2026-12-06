//
// 延迟 native trace 的 APK 测试靶子: 该库不在启动时加载, 由 NativeTraceDelayedTest
// 通过 System.loadLibrary 触发, 验证延迟 trace 在 dlopen 返回调用方之前完成解析/
// 装钩并开始记录(与 NativeDelayedHookTest 的 libdelayed 分开, 避免互相提前加载)。
//

static __attribute__((noinline)) int trace_delayed_helper(int value) {
  return value * 5 + 3;
}

/* 目标函数体内有真实调用, 保证完整栈帧(追踪要覆盖进入后的执行) */
__attribute__((visibility("default"), noinline))
int albatross_trace_delayed_java_target(int value) {
  return trace_delayed_helper(value) + 7;
}
