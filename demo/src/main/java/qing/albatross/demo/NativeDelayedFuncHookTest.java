package qing.albatross.demo;

import static qing.albatross.common.Const.ARG_INT;

import qing.albatross.annotation.FuncBackup;
import qing.albatross.annotation.FuncHook;
import qing.albatross.annotation.TargetLibrary;
import qing.albatross.nativehook.AlbNative;
import qing.albatross.nativehook.DlInfo;
import qing.albatross.nativehook.NativeFunction;

/**
 * 声明式延迟 hook(hookNativeDelayed + @FuncHook/@FuncBackup)验证：
 * 库未加载时先挂一次性加载回调，库被加载后按注解安装替换；之后再调用目标走
 * 替换方法，$Backup 直达原函数。
 *
 * 失败用异常报出（新 ART 上 assert 不生效，见仓库 AGENTS.md）。
 */
public class NativeDelayedFuncHookTest {

  @TargetLibrary("delayed_replace")
  static class ReplaceHooker {

    @FuncBackup
    static native int replaceTarget$Backup(int value);

    @FuncHook
    static int replaceTarget(int value) {
      return replaceTarget$Backup(value) + 1000;
    }
  }

  public static void test() {
    if (AlbNative.openLib("libdelayed_replace.so") != null)
      throw new IllegalStateException("libdelayed_replace.so loaded before test");

    if (!AlbNative.hookNativeDelayed(ReplaceHooker.class, null))
      throw new IllegalStateException("hookNativeDelayed returned false");

    // 加载后安装应已完成(dlopen 返回前)
    System.loadLibrary("delayed_replace");

    DlInfo lib = AlbNative.openLib("delayed_replace");
    if (lib == null)
      throw new IllegalStateException("openLib after load failed");
    long symbol = lib.getSymbolAddress("replaceTarget");
    lib.close();
    if (symbol == 0)
      throw new IllegalStateException("replaceTarget not found in libdelayed_replace.so");

    NativeFunction target = new NativeFunction(symbol, ARG_INT, ARG_INT);
    Object ret = target.call(3);
    // 原函数 helper(3)+1 = 10; 替换方法再 +1000
    if (!(ret instanceof Number) || ((Number) ret).intValue() != 1010)
      throw new IllegalStateException("target returned " + ret);
  }
}
