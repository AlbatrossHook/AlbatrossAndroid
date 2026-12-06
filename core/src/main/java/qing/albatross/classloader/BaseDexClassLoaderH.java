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

import dalvik.system.BaseDexClassLoader;
import qing.albatross.annotation.ExecutionOption;
import qing.albatross.annotation.TargetClass;
import qing.albatross.reflection.FieldDef;

/**
 * {@code dalvik.system.BaseDexClassLoader} 的镜像。
 * <p>
 * 字段走 {@link FieldDef}，原因见 {@link Element}（AOT 会把 {@code @FieldRef} 的偏移烤死）。
 * 读取点直接用目标对象做 receiver（{@code pathList.get(classLoader)}），不需要再
 * {@code Albatross.convert()} 成镜像实例。
 */
@TargetClass(value = BaseDexClassLoader.class, targetExec = ExecutionOption.DO_NOTHING)
public class BaseDexClassLoaderH {

  public static FieldDef<DexPathList> pathList;

}
