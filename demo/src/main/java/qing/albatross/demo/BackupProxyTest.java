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

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

import qing.albatross.annotation.CallWay;
import qing.albatross.annotation.ExecutionOption;
import qing.albatross.core.Albatross;
import qing.albatross.exception.AlbatrossException;

/**
 * 「backup 不能作用于代理方法」的回归（{@code Albatross.backup(proxyMethod, nativeBackup)}）。
 *
 * <p>机理：代理类（{@code java.lang.reflect.Proxy} 生成）没有自己的 dex ClassDef
 * （{@code Class::dex_class_def_idx_ == kDexNoIndex16 == 0xFFFF}）。ART 的
 * {@code ArtMethod::GetOatQuickMethodHeader} 只在 entry 等于
 * {@code art_quick_proxy_invoke_handler} 时提前返回 nullptr；一旦装钩入口改写了代理方法的
 * entry，任何走栈/取 oat 头都会落到 {@code OatFile::FindOatClass} 的
 * {@code CHECK(class_def_idx < NumClassDefs)} → abort（线上 3 起，class_def_idx=65535）。
 * 所以 {@code backupNative} 必须在入口用 {@code IsProxyMethod()} 拒绝，且代理调用/走栈
 * 保持原样。
 *
 * <p>用例分两段：
 * <ol>
 *   <li>默认契约（check=true）：Java 层参数校验先拒绝（代理实例方法的 receiver 参数
 *       与静态 backup 不匹配，抛 {@link AlbatrossException}），不触 native；</li>
 *   <li>关掉 Java 层校验直达 native 入口（check=false）：必须被 native 闸拒绝
 *       （{@code HOOK_FAIL} ⇒ 现有契约的 RuntimeException），而不是装上。</li>
 * </ol>
 * 修复前第 2 段会返回 true（装钩成功，留下坏的 backup 绑定）。
 */
public class BackupProxyTest {

  public interface Greeter {
    int greet(int v);
  }

  /** 处理器里主动走栈：让 WalkStack 命中"代理方法的 quick 帧"这一形态 */
  static final class WalkingHandler implements InvocationHandler {
    @Override
    public Object invoke(Object proxy, Method method, Object[] args) {
      Throwable t = new Throwable("proxy-frame-walk");
      int n = t.getStackTrace().length;
      return Integer.valueOf(((Integer) args[0]).intValue() * 2 + (n < 0 ? 1 : 0));
    }
  }

  /** backup 必须是 native（Albatross.backup 的既有前置条件）；本用例只验证它不被绑定 */
  static native int backupGreet(int v);

  static void check(boolean cond, String message) {
    if (!cond)
      throw new AssertionError(message);
  }

  public static void test() throws Exception {
    ClassLoader loader = BackupProxyTest.class.getClassLoader();
    Greeter greeter = (Greeter) Proxy.newProxyInstance(loader, new Class<?>[]{Greeter.class},
        new WalkingHandler());
    check(greeter.greet(3) == 6, "proxy before backup: " + greeter.greet(3));
    Method proxyMethod = greeter.getClass().getMethod("greet", int.class);
    Method backupMethod = BackupProxyTest.class.getDeclaredMethod("backupGreet", int.class);
    check(Proxy.isProxyClass(proxyMethod.getDeclaringClass()), "target must be declared by proxy class");

    /* 1) 默认契约：Java 层参数校验先拒绝（AlbatrossException 家族），不进 native。 */
    boolean javaLevelRejected = false;
    try {
      Albatross.backup(proxyMethod, backupMethod);
    } catch (AlbatrossException e) {
      javaLevelRejected = true;
    }
    check(javaLevelRejected, "default Albatross.backup(proxy, nativeBackup) must throw AlbatrossException");

    /* 2) 绕过 Java 层校验直达 native 入口：必须被 proxy 闸拒绝。
     *    HOOK_FAIL 在现有契约里映射为 RuntimeException（见 Albatross.backup 的实现），
     *    返回 true 就是"装上了"——正是修复前要避免的形态。 */
    boolean nativeLevelRejected = false;
    try {
      boolean result = Albatross.backup(proxyMethod, backupMethod, false, false, null,
          ExecutionOption.DO_NOTHING, CallWay.CURRENT);
      check(!result, "backup(proxy) must not succeed at native entry, got " + result);
    } catch (RuntimeException e) {
      nativeLevelRejected = true;
    }
    check(nativeLevelRejected, "backup(proxy) must be rejected by the native entry gate");

    /* 代理方法照常可用；处理器内部每次调用都构造 Throwable 走栈（fillInStackTrace →
     * WalkStack），证明没有留下被打断的 entry。 */
    for (int i = 0; i < 100; i++)
      check(greeter.greet(i) == i * 2, "proxy after rejected backup: " + greeter.greet(i));
    Throwable t = new Throwable("post-backup-walk");
    check(t.getStackTrace().length > 0, "stack walk after rejected backup failed");
  }
}
