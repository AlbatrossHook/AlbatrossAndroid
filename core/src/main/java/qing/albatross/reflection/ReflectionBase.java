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
package qing.albatross.reflection;

import java.lang.reflect.Field;
import java.lang.reflect.GenericArrayType;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;

public abstract class ReflectionBase {
  public Class<?> getRealType() {
    return Object.class;
  }

  public Class<?> getExpectType() {
    return Object.class;
  }

  public static Class<?> getGenericType(Type genericType) {
    if (genericType instanceof ParameterizedType) {
      ParameterizedType type = (ParameterizedType) genericType;
      Type[] types = type.getActualTypeArguments();
      if (types.length > 0) {
        return resolveType(types[0]);
      }
    }
    return null;
  }

  /**
   * 把一个 {@link Type} 解析成 {@link Class}。
   * <p>
   * 关键点：引用类型的数组（例如 {@code FieldDef<MirrorClass[]>}）在 ART 的 SignatureParser 里
   * 是 {@link GenericArrayType} 而不是 {@code Class}。旧实现只认 {@code Class}/{@code ParameterizedType}，
   * 于是数组泛型解析成 null —— {@code hookClassInternal} 的 FieldDef 绑定会跳过"类型检查 +
   * 镜像依赖注册"，被依赖的镜像类（它的字段 FieldDef）永远不会绑定，读取方拿到的 FieldDef 是 null。
   * 这里按组件类型重新构造数组 Class（{@code Array.newInstance(component, 0).getClass()}）。
   */
  private static Class<?> resolveType(Type t) {
    if (t instanceof Class<?>)
      return (Class<?>) t;
    if (t instanceof ParameterizedType)
      return resolveType(((ParameterizedType) t).getRawType());
    if (t instanceof GenericArrayType) {
      Class<?> component = resolveType(((GenericArrayType) t).getGenericComponentType());
      if (component != null)
        return java.lang.reflect.Array.newInstance(component, 0).getClass();
    }
    return null;
  }
  public abstract boolean isStatic();

  public static Class<?> getFieldGenericType(Field field) {
    Type genericType = field.getGenericType();
    return getGenericType(genericType);
  }

  public static class GenericClass<T> {
    public GenericClass() {
    }
  }

}
