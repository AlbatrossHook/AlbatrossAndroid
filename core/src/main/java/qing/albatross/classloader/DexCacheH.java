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
package qing.albatross.classloader;

import qing.albatross.annotation.TargetClass;
import qing.albatross.reflection.FieldDef;
import qing.albatross.reflection.LongFieldDef;

/**
 * {@code java.lang.DexCache} 的镜像。
 * <p>
 * 字段走 {@link FieldDef}/{@link LongFieldDef}，原因见 {@link Element}（AOT 会把 {@code @FieldRef}
 * 的偏移烤死）。绑定时机：{@code ClassH.dexCache} 的 {@code FieldDef<DexCacheH>} 让本类作为依赖
 * 被 {@code hookClass} 递归绑定。
 */
@TargetClass
public class DexCacheH {

  public static FieldDef<String> location;

  /** Holds C pointer to dexFile. 读不出来（未绑定/不可访问）时返回 null，调用方按"查不到"降级。 */
  public static LongFieldDef dexFile;

  /**
   * 读 {@code DexCache.dexFile}，失败返回 null。
   * <p>
   * 不用 {@link LongFieldDef#get(Object)} 是因为它把异常吞成 0，而 0 在这里会被当成合法 dex 指针
   * 继续查索引（静默漏掉调用方）；调用方原本按 null 走"查不到→回退"分支。
   */
  public static Long dexFileOf(Object dexCache) {
    if (dexCache == null || dexFile == null)
      return null;
    try {
      return dexFile.getField().getLong(dexCache);
    } catch (Throwable ignore) {
      return null;
    }
  }

}
