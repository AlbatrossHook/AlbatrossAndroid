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

import java.io.File;

import dalvik.system.DexFile;
import qing.albatross.annotation.TargetClass;
import qing.albatross.reflection.FieldDef;

/**
 * {@code dalvik.system.DexPathList$Element} 的镜像。
 * <p>
 * 字段走 {@link FieldDef}（运行期 {@code java.lang.reflect.Field.get}）而不是 {@code @FieldRef}：
 * 镜像字段的偏移是运行期改写的，AOT 编译过的读取方会在 dex2oat 时把偏移烤进机器码，运行期改写
 * 无效、会读到目标对象里**别的字段**。
 * <p>
 * 本类通过 {@code DexPathList.dexElements} 的泛型类型 {@code FieldDef<Element[]>} 成为依赖，由
 * {@code hookClass} 递归绑定时初始化上面的 FieldDef，因此不需要自己调用 {@code Albatross.hookClass()}。
 */
@TargetClass
public class Element {

  public static FieldDef<File> path;

  public static FieldDef<DexFile> dexFile;

}
