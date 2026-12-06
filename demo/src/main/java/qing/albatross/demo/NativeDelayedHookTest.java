package qing.albatross.demo;

import static qing.albatross.common.Const.ARG_INT;

import java.util.concurrent.atomic.AtomicInteger;

import qing.albatross.nativehook.AlbNative;
import qing.albatross.nativehook.DelayedHookRecord;
import qing.albatross.nativehook.DlInfo;
import qing.albatross.nativehook.NativeFunction;

/**
 * 延迟 hook(指令级)的 Java 端到端验证：
 * 目标库尚未加载 → hookInstructionDelayed 登记 → System.loadLibrary 触发安装
 * （安装与完成回调都在 dlopen 返回前）→ enter 回调命中 → 卸载后不再命中。
 *
 * 失败用异常报出（新 ART 上 assert 不生效，见仓库 AGENTS.md）。
 */
public class NativeDelayedHookTest {

  private static final AtomicInteger enterCount = new AtomicInteger();
  private static final AtomicInteger appliedCount = new AtomicInteger();
  private static volatile int appliedState = -1;
  private static volatile long appliedAddress;

  public static void test() {
    // 1) 靶子库必须尚未加载
    if (AlbNative.openLib("libdelayed.so") != null)
      throw new IllegalStateException("libdelayed.so loaded before test");

    // 2) 登记延迟插桩 hook
    DelayedHookRecord record = AlbNative.hookInstructionDelayed("delayed",
        "albatross_delayed_java_target",
        (context, userdata) -> enterCount.incrementAndGet(), null, null,
        r -> {
          appliedCount.incrementAndGet();
          appliedState = r.getState();
          appliedAddress = r.getAddress();
        });
    if (record == null)
      throw new IllegalStateException("hookInstructionDelayed returned null");
    if (record.getState() != DelayedHookRecord.PENDING)
      throw new IllegalStateException("state after register=" + record.getState());
    if (appliedCount.get() != 0)
      throw new IllegalStateException("applied fired before load: " + appliedCount.get());

    // 3) 加载靶子库: 解析/安装/回调都应发生在 dlopen 返回之前
    System.loadLibrary("delayed");
    if (appliedCount.get() != 1)
      throw new IllegalStateException("applied count=" + appliedCount.get());
    if (appliedState != DelayedHookRecord.APPLIED)
      throw new IllegalStateException("applied state=" + appliedState);
    if (record.getState() != DelayedHookRecord.APPLIED)
      throw new IllegalStateException("record state=" + record.getState());
    if (appliedAddress == 0 || record.getAddress() != appliedAddress)
      throw new IllegalStateException("bad address " + record.getAddress() + "/" + appliedAddress);

    // 4) 调用目标: enter 命中, 插桩不改变返回值
    DlInfo lib = AlbNative.openLib("delayed");
    if (lib == null)
      throw new IllegalStateException("openLib after load failed");
    long symbol = lib.getSymbolAddress("albatross_delayed_java_target");
    lib.close();
    if (symbol == 0 || symbol != appliedAddress)
      throw new IllegalStateException("symbol address mismatch " + symbol + "/" + appliedAddress);

    NativeFunction target = new NativeFunction(symbol, ARG_INT, ARG_INT);
    Object ret = target.call(3);
    if (!(ret instanceof Number) || ((Number) ret).intValue() != 10)
      throw new IllegalStateException("target returned " + ret);
    if (enterCount.get() != 1)
      throw new IllegalStateException("enter count=" + enterCount.get());

    // 5) 卸载后不再回调, 句柄状态查询失效
    if (!record.unHook())
      throw new IllegalStateException("unHook failed");
    target.call(3);
    if (enterCount.get() != 1)
      throw new IllegalStateException("enter fired after unhook: " + enterCount.get());
    if (record.getState() != -1)
      throw new IllegalStateException("state after unhook=" + record.getState());
  }
}
