/*
 * Copyright 2025 QingWan (qingwanmail@foxmail.com)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package qing.albatross.demo;

import static qing.albatross.common.Const.ARG_INT;
import static qing.albatross.common.Const.ARG_PTR;

import java.util.concurrent.atomic.AtomicInteger;

import qing.albatross.core.Albatross;
import qing.albatross.nativehook.AlbNative;
import qing.albatross.nativehook.DelayedHookRecord;
import qing.albatross.nativehook.DlInfo;
import qing.albatross.nativehook.NativeFunction;

/**
 * 按偏移的延迟 hook(Java 侧)验证：目标符号拿不到（未导出/只有 ID 里的地址/so 从 apk
 * 直载时 maps 里只有 apk 路径）时，用 ELF vaddr 登记。分两段：
 *
 * <p>1) 靶子库 libdelayed_offset.so 自报目标函数 vaddr（dladdr 求差），按偏移登记后由
 * 库内直连调用目标，验证 hook 落在正确的函数上。这段不依赖符号查找，因此在
 * extractNativeLibs=false（so 从 apk 直载）的打包下同样成立。
 *
 * <p>2) 若能定位 libalbatross_base，再验证 DlInfo 换算：offset = 符号地址 - 模块基址，
 * 按偏移登记的地址必须等于符号地址；数据符号的偏移判 FAILED。
 *
 * 失败用异常报出（新 ART 上 assert 不生效，见仓库 AGENTS.md）。
 */
public class NativeDelayedOffsetTest {

  private static final AtomicInteger enterCount = new AtomicInteger();
  private static final AtomicInteger appliedCount = new AtomicInteger();
  private static volatile int appliedState = -1;

  static native long targetVaddr();

  static native int callTarget(int value);

  public static void test() {
    testDemoLibByOffset();
    testModuleBaseAndSymbolOffset();
  }

  private static void testDemoLibByOffset() {
    System.loadLibrary("delayed_offset");
    long vaddr = targetVaddr();
    if (vaddr == 0)
      throw new IllegalStateException("libdelayed_offset.so self-reported vaddr is 0");

    enterCount.set(0);
    appliedCount.set(0);
    appliedState = -1;
    DelayedHookRecord record = AlbNative.hookInstructionDelayed("delayed_offset", vaddr,
        (context, userdata) -> enterCount.incrementAndGet(), null, null,
        r -> {
          appliedCount.incrementAndGet();
          appliedState = r.getState();
        });
    if (record == null)
      throw new IllegalStateException("hookInstructionDelayed(offset) returned null");
    // 靶子库已加载 → 立即安装
    if (appliedCount.get() != 1 || appliedState != DelayedHookRecord.APPLIED)
      throw new IllegalStateException("applied state=" + appliedState);
    if (record.getState() != DelayedHookRecord.APPLIED || record.getAddress() == 0)
      throw new IllegalStateException("record state/address=" + record.getState() + "/"
          + record.getAddress());

    // 库内直连调用目标(不走符号查找): enter 命中即证明 hook 落在目标函数上
    int ret = callTarget(3);
    if (ret != 14) // helper(3)+1 = 14, 插桩不改变返回值
      throw new IllegalStateException("target returned " + ret);
    if (enterCount.get() != 1)
      throw new IllegalStateException("enter count=" + enterCount.get());

    if (!record.unHook())
      throw new IllegalStateException("unHook failed");
    callTarget(3);
    if (enterCount.get() != 1)
      throw new IllegalStateException("enter after unhook=" + enterCount.get());
  }

  private static void testModuleBaseAndSymbolOffset() {
    DlInfo lib = AlbNative.openLib("albatross_base");
    if (lib == null) {
      // extractNativeLibs=false 的打包下 maps 里只有 apk 路径, 符号解析不可用;
      // 按偏移的能力已由上一段(dladdr 自报 vaddr + 库内直连调用)覆盖
      Albatross.log("NativeDelayedOffsetTest: albatross_base not locatable, skip DlInfo section");
      return;
    }
    // 混淆构建里除"嵌入方自举入口"外的公开 API 都按 seed 改名，按名解析不到
    // 。
    // base + 偏移解析能力两种构建都验；"空源返回 null"是 AlbatrossCompileCModule
    // 专属语义，只在能按名解析到时断言（不许对任意目标乱调）。
    long symbol = lib.getSymbolAddress("AlbatrossCompileCModule");
    final boolean semanticCheck = symbol != 0;
    if (!semanticCheck)
      symbol = lib.getSymbolAddress("AlbatrossAndroidInit");
    long base = lib.getModuleBase();
    lib.close();
    if (symbol == 0 || base == 0 || symbol <= base)
      throw new IllegalStateException("bad symbol/base " + symbol + "/" + base);
    long offset = symbol - base;

    enterCount.set(0);
    appliedCount.set(0);
    appliedState = -1;
    DelayedHookRecord record = AlbNative.hookInstructionDelayed("albatross_base", offset,
        (context, userdata) -> enterCount.incrementAndGet(), null, null,
        r -> {
          appliedCount.incrementAndGet();
          appliedState = r.getState();
        });
    if (record == null)
      throw new IllegalStateException("hookInstructionDelayed(offset) returned null");
    if (appliedCount.get() != 1 || appliedState != DelayedHookRecord.APPLIED)
      throw new IllegalStateException("applied state=" + appliedState);
    if (record.getAddress() != symbol)
      throw new IllegalStateException("address mismatch " + record.getAddress() + "/" + symbol);

    // 调用目标(空源直接返回 null), enter 必须命中。仅在按名解析到
    // AlbatrossCompileCModule 时做：其它符号没有"空源安全"语义。
    if (semanticCheck) {
      NativeFunction target = new NativeFunction(symbol, ARG_PTR, ARG_PTR, ARG_PTR, ARG_PTR,
          ARG_PTR, ARG_INT, ARG_PTR, ARG_INT);
      Object ret = target.call(null, null, null, null, 0, null, 0);
      // ARG_PTR 返回按 Long 装箱, 空指针即 0
      if (ret != null && (!(ret instanceof Number) || ((Number) ret).longValue() != 0))
        throw new IllegalStateException("expected null/0, got " + ret);
      if (enterCount.get() != 1)
        throw new IllegalStateException("enter count=" + enterCount.get());
    }

    if (!record.unHook())
      throw new IllegalStateException("unHook failed");
    if (semanticCheck) {
      NativeFunction target = new NativeFunction(symbol, ARG_PTR, ARG_PTR, ARG_PTR, ARG_PTR,
          ARG_PTR, ARG_INT, ARG_PTR, ARG_INT);
      target.call(null, null, null, null, 0, null, 0);
      if (enterCount.get() != 1)
        throw new IllegalStateException("enter after unhook=" + enterCount.get());
    }

    // 偏移落在不可执行段(数据符号所在的 RW 映射)必须判 FAILED 而不是改写数据
    DlInfo dataLib = AlbNative.openLib("albatross_base");
    if (dataLib == null)
      throw new IllegalStateException("openLib albatross_base failed (data symbol)");
    long dataSymbol = dataLib.getSymbolAddress("_q_libc_page_size");
    dataLib.close();
    if (dataSymbol == 0) {
      // so 从 apk 直载时走内存 ELF 模式, 只解析函数符号(数据符号的 st_value 不是
      // 代码地址, 有意不解析), 该子项跳过; "不可执行偏移必须拒绝"由 C 测试覆盖
      Albatross.log("NativeDelayedOffsetTest: data symbol unavailable, skip bad-offset check");
      return;
    }
    if (dataSymbol <= base)
      throw new IllegalStateException("bad data symbol address " + dataSymbol);
    DelayedHookRecord bad = AlbNative.hookInstructionDelayed("albatross_base",
        dataSymbol - base, (context, userdata) -> {
        }, null, null, null);
    if (bad == null)
      throw new IllegalStateException("bad-offset register returned null");
    if (bad.getState() != DelayedHookRecord.FAILED)
      throw new IllegalStateException("bad-offset state=" + bad.getState());
    bad.unHook();
  }
}
