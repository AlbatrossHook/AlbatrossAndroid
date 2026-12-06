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

import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicInteger;

import qing.albatross.annotation.ExecutionOption;
import qing.albatross.annotation.MethodHook;
import qing.albatross.annotation.TargetClass;
import qing.albatross.core.Albatross;

/**
 * 调用方发现的**两条 dex 入口**都要能工作，而且默认必须走快的那条：
 *
 * <ol>
 *   <li>cookie 路径（A10+）：{@code DexFile.mInternalCookie} 是 {@code long[]}，一个 APK 的多个
 *       dex 共享同一个 Element —— 遍历不到就会漏扫除第一个之外的所有 dex（真实 bug）。</li>
 *   <li>回退路径（≤P，{@code mCookie} 是 int/int[]）：退回"逐类枚举 + 逐类精扫"。这条路径平时
 *       没有设备能覆盖，用 {@link Albatross#setForceNoDexCookie(boolean)} 强制走一遍。</li>
 * </ol>
 *
 * <p>另外断言诊断计数：正常路径 cookieOk 增长、cookieUnavailable **不**增长 —— 防止
 * "cookie 解析悄悄坏了、全程退化回逐类枚举"这种只有性能退化、功能仍正常的回归。
 *
 * <p>需要 JIT（只有 java lane {@code --jit} 有区分力），见 {@link InlineTestSupport}。
 */
public class InlineDexPathTest {

  static final AtomicInteger hits = new AtomicInteger();

  static class Callee {
    static int value(int x) {
      return x + 1;
    }
  }

  static class Caller {
    static int call(int x) {
      return Callee.value(x) * 9 + 4;
    }
  }

  @TargetClass(Callee.class)
  static class CalleeHook {
    @MethodHook(isStatic = true)
    static int value(int x) {
      hits.incrementAndGet();
      return x + 3000;
    }
  }

  public static void test() {
    if (!InlineTestSupport.jitAvailable()) {
      throw TestRunner.skip("JIT 未开启（-Xint 宿主）：用 JIT 宿主 跑本类");
    }
    Method caller;
    try {
      caller = Caller.class.getDeclaredMethod("call", int.class);
    } catch (NoSuchMethodException e) {
      throw TestRunner.skip("找不到测试方法: " + e);
    }
    TestRunner.run("defaultPathDecompilesCallers", () -> {
      InlineTestSupport.check(
          InlineTestSupport.warmDecompileCompile(caller, () -> Caller.call(0), ExecutionOption.JIT_OPTIMIZED),
          "调用方编不上：" + InlineTestSupport.describe(caller));
      int[] before = Albatross.getInlinePreventStats();
      InlineTestSupport.check(before != null && before.length == 4, "getInlinePreventStats 返回异常");
      int r = Albatross.hookClass(CalleeHook.class);
      InlineTestSupport.check(r > 0, "hookClass -> " + r);
      try {
        int[] after = Albatross.getInlinePreventStats();
        boolean usedCookie = after[0] > before[0];              // [0] = cookie 解析成功次数
        boolean fellBack = after[1] > before[1];                // [1] = cookie 不可用次数
        InlineTestSupport.check(usedCookie || fellBack,
            "默认路径既没走 cookie 也没走回退（cookieOk " + before[0] + "->" + after[0]
                + " cookieUnavailable " + before[1] + "->" + after[1] + "）");
        if (usedCookie) {
          // A10+ 的正常形态：解析成功、且**不允许**同时出现不可用（否则说明 cookie 悄悄坏了，
          // 全程退化回逐类枚举 —— 功能仍对，只有性能回归，必须由这条断言兜住）
          InlineTestSupport.check(!fellBack,
              "正常路径出现了 cookie 不可用（cookieUnavailable " + before[1] + " -> " + after[1]
                  + "），说明 DexFile cookie 解析退化了");
          // [2]=建索引次数、[3]=索引查询次数。索引按 DexFile* 缓存（dex 不可变），同一进程里
          // 前面的用例可能已经建过 —— 所以"索引在起作用"的判据是**查询次数增长**，不是重建。
          InlineTestSupport.check(after[3] > before[3],
              "cookie 路径没有查过 dex invoke 索引（indexQueries " + before[3] + " -> " + after[3] + "）");
        } else {
          // ≤P：mInternalCookie 不是 long[]，逐类枚举是唯一的路径（预期行为，不是失败）
          Albatross.log("InlineDexPathTest: 平台不支持 dex cookie（≤P），本用例只验证回退路径");
          InlineTestSupport.check(after[3] == before[3],
              "回退路径不该建 dex invoke 索引（indexBuilt " + before[3] + " -> " + after[3] + "）");
        }
        InlineTestSupport.check(!Albatross.isCompiled(caller),
            "调用方仍是编译态：" + InlineTestSupport.describe(caller));
      } finally {
        Albatross.unhookClass(CalleeHook.class);
      }
    });

    TestRunner.run("fallbackEnumerationStillFindsCallers", () -> {
      InlineTestSupport.check(
          InlineTestSupport.warmDecompileCompile(caller, () -> Caller.call(0), ExecutionOption.JIT_OPTIMIZED),
          "调用方编不上：" + InlineTestSupport.describe(caller));
      int[] before = Albatross.getInlinePreventStats();
      Albatross.setForceNoDexCookie(true);
      try {
        int r = Albatross.hookClass(CalleeHook.class);
        InlineTestSupport.check(r > 0, "hookClass -> " + r);
        try {
          int[] after = Albatross.getInlinePreventStats();
          InlineTestSupport.check(after[1] > before[1],
              "强制关闭 cookie 之后没有走回退路径（cookieUnavailable 没增长）");
          InlineTestSupport.check(!Albatross.isCompiled(caller),
              "回退路径（逐类枚举）没有把调用方 decompile 掉：" + InlineTestSupport.describe(caller));
          hits.set(0);
          int result = Caller.call(1);
          InlineTestSupport.check(hits.get() == 1,
              "回退路径下 hook 没命中：" + hits.get() + " 次");
          InlineTestSupport.check(result == 3001 * 9 + 4, "hook 后的返回值不对: " + result);
          Albatross.log("InlineDexPathTest ok: result=" + result);
        } finally {
          Albatross.unhookClass(CalleeHook.class);
        }
      } finally {
        Albatross.setForceNoDexCookie(false);
      }
    });
  }
}
