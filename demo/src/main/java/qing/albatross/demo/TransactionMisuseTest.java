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

import qing.albatross.core.Albatross;

/**
 * 事务误用回归：没有配对的 {@link Albatross#transactionBegin()}，却调用
 * {@link Albatross#transactionEnd(boolean)}，不得把全局 hidden-api 事务层数
 * （{@link Albatross#transactionLevel()}）减成负数。
 *
 * <p>缺陷（审核发现，P1）：native 侧 {@code setHiddenApiExemptions_transaction_end()}
 * 原先无条件 {@code --albatross_transactionLevel}。坏插件/异常路径/跨线程误配在层数
 * 已经是 0 时调 End，会把它打成 -1；之后 {@code transactionBegin()} 的
 * {@code level == 0} 分支永不成立 —— {@code Jit::updateOatMaps()} 不再执行、hidden-api
 * allow_all 也不再设置，后续装钩在没有豁免的环境里静默降级/失败，并且每再 End 一次
 * 继续变负。现有告警只覆盖 {@code txState == null && level > 0} 的跨线程误用，
 * level==0 的 stray End 完全静默。
 *
 * <p>修复后：{@code setHiddenApiExemptions_transaction_end()} 在 level &lt;= 0 时保持原值
 * 直接返回 0；{@code transactionEndNative()} 在"本线程无事务状态且全局 level &lt;= 0"时
 * 提前返回 0（不做 hidden-api recover/clear、不 memory_commit_all_page），并打一条
 * 限次 WARN。
 *
 * <p>判据（先误用、再合法事务）：
 * <ol>
 *   <li>连续两次 stray {@code transactionEnd(true)} 后进程仍存活（走到断言即存活）、
 *       {@code transactionLevel()} 仍为 0、调用返回 0；</li>
 *   <li>随后正常 {@code transactionBegin()} 必须返回 1（从 0 层开启，= 走了
 *       {@code level == 0} 分支），{@code transactionEnd(true)} 后层数回到 0。</li>
 * </ol>
 *
 * <p>修复前第 1 步后 level 是 -2、第 2 步 begin 返回 -1，本类必失败。
 * 失败用显式抛异常而非 {@code assert}：release 变体里 R8 会剥离断言（见 AGENTS.md）。
 */
public class TransactionMisuseTest {

  static void check(boolean cond, String msg) {
    if (!cond)
      throw new AssertionError(msg);
  }

  public static void test() {
    int level = Albatross.transactionLevel();
    check(level == 0, "测试起点全局事务层数应为 0（实际 " + level + "）");
    /* 1) 没有 Begin 的 End：不能把全局 level 减成负数。两次以上覆盖"继续负数"的累加形态。 */
    int first = Albatross.transactionEnd(true);
    int second = Albatross.transactionEnd(true);
    int afterMisuse = Albatross.transactionLevel();
    check(afterMisuse == 0,
        "stray transactionEnd 后 transactionLevel() 应保持 0（实际 " + afterMisuse + "）");
    check(first == 0 && second == 0,
        "stray transactionEnd 应返回 0（已在最外层），实际 first=" + first + " second=" + second);
    /* 2) 误用之后合法事务仍能从 level==0 开启；该分支负责 Jit::updateOatMaps() 与
     *    hidden-api allow_all 的设置，level 变负时它不会被走到。 */
    int begin = Albatross.transactionBegin();
    check(begin == 1, "stray End 之后 transactionBegin() 应从 0 层开启并返回 1（实际 " + begin + "）");
    int inTransaction = Albatross.transactionLevel();
    check(inTransaction == 1, "transactionBegin() 后 transactionLevel() 应为 1（实际 " + inTransaction + "）");
    /* 事务内做一次正常提交（任务队列可能为空）：合法路径 End 必须仍返回 0（归零）。 */
    int end = Albatross.transactionEnd(true);
    int finalLevel = Albatross.transactionLevel();
    check(end == 0, "合法 transactionEnd(true) 应返回 0（实际 " + end + "）");
    check(finalLevel == 0, "合法事务结束后 transactionLevel() 应为 0（实际 " + finalLevel + "）");
  }
}
