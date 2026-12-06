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
package qing.albatross.nativehook;

/** {@link StalkerIterator} 的内部实现, 仅在 native 回调栈上创建。 */
final class StalkerIteratorImpl implements StalkerIterator {

  private final long iterator;
  private boolean consumedAnyInstruction;
  private boolean keptAnyInstruction;

  StalkerIteratorImpl(long iterator) {
    this.iterator = iterator;
  }

  @Override
  public boolean next() {
    boolean hasNext = AlbNative.stalkerIteratorNext(iterator);
    if (hasNext)
      consumedAnyInstruction = true;
    return hasNext;
  }

  @Override
  public long address() {
    return AlbNative.stalkerIteratorAddress(iterator);
  }

  @Override
  public int size() {
    return AlbNative.stalkerIteratorSize(iterator);
  }

  @Override
  public String mnemonic() {
    return AlbNative.stalkerIteratorMnemonic(iterator);
  }

  @Override
  public String operands() {
    return AlbNative.stalkerIteratorOperands(iterator);
  }

  @Override
  public void keep() {
    keptAnyInstruction = true;
    AlbNative.stalkerIteratorKeep(iterator);
  }

  @Override
  public void putCallout(StalkerCallout callout) {
    AlbNative.stalkerIteratorPutCallout(iterator, callout);
  }

  /**
   * 兜底: transformer 异常中断或从未 keep 任何指令时, 按默认策略保留全部指令,
   * 避免空块/残块破坏执行流。
   * <p>
   * 注意"已消费但未 keep"的那条指令仍留在 native 待写队列里: 此时直接
   * {@link #next()} 会按"隐式跳过"把它丢掉, 生成的块就少一条指令。少的若恰好
   * 是栈调整(如 {@code sub sp, #4}), 每次调用栈指针都会漂移, epilogue 最终弹出
   * 野地址(arm32 真机实测: 跳进 ART sentinel 页, capstone 解码时 SEGV)。
   * 所以中断后必须先 {@link #keep()} 再继续。
   *
   * @param transformCompleted transformer 是否正常返回(true=尊重它 keep/skip 的选择)
   */
  void ensureTransformed(boolean transformCompleted) {
    if (transformCompleted && keptAnyInstruction)
      return;
    if (consumedAnyInstruction)
      keep();
    while (next())
      keep();
    // 未消费任何指令的块同样按原样保留: native 侧空 transform 会保留块首指令
    if (!consumedAnyInstruction) {
      if (AlbNative.stalkerIteratorNext(iterator)) {
        AlbNative.stalkerIteratorKeep(iterator);
      }
    }
  }
}
