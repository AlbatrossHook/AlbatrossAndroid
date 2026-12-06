package qing.albatross.demo;

import java.util.concurrent.atomic.AtomicInteger;

import qing.albatross.nativehook.AlbNative;
import qing.albatross.nativehook.SearchCallback;

/**
 * 验证 native 库加载通知（AlbNative.registerLibraryCallback）端到端可用：
 * 注册回调 → System.loadLibrary 触发真实 dlopen → 回调携带请求名/句柄触发；
 * 库名过滤器生效；回调返回 false 自动注销。
 *
 * 失败用异常报出（新 ART 上 assert 不生效，见仓库 AGENTS.md）。
 */
public class NativeLibraryCallbackTest {

  private static final AtomicInteger allCount = new AtomicInteger();
  private static final AtomicInteger filteredCount = new AtomicInteger();
  private static final AtomicInteger oneShotCount = new AtomicInteger();
  private static volatile String lastSymbol;
  private static volatile long lastHandle;

  public static void test() {
    // 回调参数沿用 SearchCallback.match(库名请求名, dlopen 句柄, dlopen flags, 序号)
    SearchCallback all = (symbol, addr, size, idx) -> {
      allCount.incrementAndGet();
      lastSymbol = symbol;
      lastHandle = addr;
      return true;
    };
    SearchCallback filtered = (symbol, addr, size, idx) -> {
      filteredCount.incrementAndGet();
      lastHandle = addr;
      return true;
    };
    SearchCallback oneShot = (symbol, addr, size, idx) -> {
      oneShotCount.incrementAndGet();
      return false; // 一次性：命中后自动注销
    };

    AlbNative.registerLibraryCallback(all, null);
    AlbNative.registerLibraryCallback(filtered, "libGLESv2.so");
    AlbNative.registerLibraryCallback(oneShot, "libOpenSLES.so");

    // 先加载另一个库：无过滤回调命中，带过滤的回调不命中（过滤器生效）
    System.loadLibrary("EGL");
    if (allCount.get() == 0)
      throw new IllegalStateException("load callback not fired for libEGL.so");
    if (filteredCount.get() != 0)
      throw new IllegalStateException("filtered callback fired for non-matching library");

    System.loadLibrary("GLESv2");
    if (filteredCount.get() != 1)
      throw new IllegalStateException("filtered callback count=" + filteredCount.get());
    if (lastHandle == 0)
      throw new IllegalStateException("callback got null dlopen handle");
    if (lastSymbol == null || !lastSymbol.contains("libGLESv2.so"))
      throw new IllegalStateException("unexpected library name: " + lastSymbol);

    // 一次性回调：命中一次后自动注销，后续加载不再回调。
    // 不用 jnigraphics：Android 8/9 上 libjnigraphics.so 已由 boot ClassLoader(0x0)
    // 预加载，app ClassLoader 再 loadLibrary 会抛 UnsatisfiedLinkError；GLESv3 在
    // API 18+ 均存在且未由 boot ClassLoader 占用。
    System.loadLibrary("OpenSLES");
    if (oneShotCount.get() != 1)
      throw new IllegalStateException("one-shot callback count=" + oneShotCount.get());
    System.loadLibrary("GLESv3");
    if (oneShotCount.get() != 1)
      throw new IllegalStateException("one-shot callback fired again: " + oneShotCount.get());
  }
}
