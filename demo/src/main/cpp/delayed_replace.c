//
// 声明式延迟 hook(hookNativeDelayed + @FuncHook)的靶子: 导出符号名与 Java 侧
// 方法名一致(C 链接), 由 NativeDelayedFuncHookTest 在库加载后验证替换生效。
//

static __attribute__((noinline)) int replace_helper(int value) {
  return value * 2 + 3;
}

__attribute__((visibility("default"), noinline))
int replaceTarget(int value) {
  return replace_helper(value) + 1;
}
