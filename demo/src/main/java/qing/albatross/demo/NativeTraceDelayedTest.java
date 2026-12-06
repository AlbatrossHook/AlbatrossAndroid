package qing.albatross.demo;

import static qing.albatross.common.Const.ARG_INT;

import qing.albatross.nativehook.AlbNative;
import qing.albatross.nativehook.DlInfo;
import qing.albatross.nativehook.NativeFunction;

/**
 * 内置默认 native trace 的延迟启动（Java 面，flags bit2 = TRACE_FLAG_DELAYED）：
 * 目标库尚未加载 → stalkerTraceFunction 登记（PENDING）→ System.loadLibrary 触发
 * 后自动解析并开始（安装早于 dlopen 返回）→ 目标首次执行即被记录 → stop + dump 非空。
 *
 * <p>靶子库是专属夹具 libtrace_delayed.so（与 NativeDelayedHookTest 的 libdelayed 分开，
 * 避免互相提前加载）。Java / native / CModule 三个面共用同一份实现，native 侧同类用例
 * 见 test/stalker_default_trace_test.cpp 的 c_api_delayed_starts_on_load。
 *
 * <p>失败用异常报出（新 ART 上 assert 不生效，见仓库 AGENTS.md）。
 */
public class NativeTraceDelayedTest {

  public static void test() {
    // 1) 靶子库必须尚未加载
    if (AlbNative.openLib("libtrace_delayed.so") != null)
      throw new IllegalStateException("libtrace_delayed.so loaded before test");

    // 2) 延迟登记: 返回 true = 已登记等待(不是"已开始")
    boolean ok = AlbNative.stalkerTraceFunction("libtrace_delayed.so",
        "albatross_trace_delayed_java_target", 0, 10000, 0,
        AlbNative.TRACE_FLAG_DELAYED, "");
    if (!ok)
      throw new IllegalStateException("delayed trace register failed");

    // 3) 状态: PENDING → 加载 → RUNNING
    String status = AlbNative.stalkerTraceStatus();
    if (status == null || !status.contains("\"pending\":true")
        || !status.contains("\"running\":false"))
      throw new IllegalStateException("status before load: " + status);
    System.loadLibrary("trace_delayed");
    status = AlbNative.stalkerTraceStatus();
    if (status == null || !status.contains("\"running\":true")
        || !status.contains("\"pending\":false"))
      throw new IllegalStateException("status after load: " + status);

    // 4) 调用目标: 首次调用就应被记录(钩子在 dlopen 返回前装好)
    DlInfo lib = AlbNative.openLib("trace_delayed");
    if (lib == null)
      throw new IllegalStateException("openLib after load failed");
    long symbol = lib.getSymbolAddress("albatross_trace_delayed_java_target");
    lib.close();
    if (symbol == 0)
      throw new IllegalStateException("symbol address 0");
    NativeFunction target = new NativeFunction(symbol, ARG_INT, ARG_INT);
    Object ret = target.call(10);
    if (!(ret instanceof Number) || ((Number) ret).intValue() != 60)
      throw new IllegalStateException("target returned " + ret);

    // 5) 停止并 dump: 记录里能看到目标符号名、入口段 CALL 记录与返回值
    if (!AlbNative.stalkerTraceStop())
      throw new IllegalStateException("stalkerTraceStop failed");
    String dump = AlbNative.stalkerTraceDump(0);
    if (dump == null || !dump.contains("albatross_trace_delayed_java_target"))
      throw new IllegalStateException("dump missing target symbol");
    // 入口段(补丁后的序言与首个 bl 的 CALL 记录): 曾因 arm64 跳板重定位长度
    // 取自未初始化的栈变量而静默丢失, 已修(
    // trace-entry-segment-20261013.md); 首次调用 target(10): 实参 10 + 返回值 60
    if (!dump.contains("> ") || !dump.contains("=0xa,"))
      throw new IllegalStateException("dump missing entry-segment call record");
    if (!dump.contains("=0x3c,"))
      throw new IllegalStateException("dump missing first-call return value");
  }
}
