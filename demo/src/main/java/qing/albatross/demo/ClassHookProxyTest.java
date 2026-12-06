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
import java.util.concurrent.atomic.AtomicInteger;

import qing.albatross.common.HookResult;
import qing.albatross.core.Albatross;

/**
 * 「装钩主路径不能改写代理方法 entry」的回归：
 * 反射直调 {@code Albatross.backupAndHookNative(proxyMethod, hook, null, 0, 0)}。
 *
 * <p>机理：{@code backupAndHookNative} 是类 hook / {@code hookClass} / {@code @MethodHook}
 * 的底层入口，接收 Java 侧传入的任意 {@code reflect.Member}。代理类（
 * {@code java.lang.reflect.Proxy} 生成）没有 dex ClassDef：
 * {@code Class::dex_class_def_idx_ == kDexNoIndex16 == 0xFFFF}。ART 的
 * {@code ArtMethod::GetOatQuickMethodHeader} 只在 entry 等于
 * {@code art_quick_proxy_invoke_handler} 时提前返回 nullptr；装钩把 entry 换成 trampoline
 * 后，任何走栈/取 oat 头都会落到 {@code OatFile::FindOatClass} 的
 * {@code CHECK(class_def_idx < dex_file.NumClassDefs())} → abort（线上 3 台设备，
 * class_def_idx=65535 / NumClassDefs()=4054）。
 *
 * <p>修复前：本调用返回 {@code HOOK_SUCCESS}（0）且代理方法 entry 被改写，处理器内部
 * 构造 Throwable 走栈时触发上述 abort（进程 SIGABRT）。
 * 修复后：返回 {@code HOOK_FAIL}（1），代理调用继续走 InvocationHandler，走栈正常。
 */
public class ClassHookProxyTest {

  public interface Greeter {
    int greet(int v);
  }

  static final AtomicInteger handlerCalls = new AtomicInteger();
  static final AtomicInteger hookCalls = new AtomicInteger();

  /** 处理器里主动走栈：让 WalkStack 命中"代理方法的 quick 帧"这一形态 */
  static final class WalkingHandler implements InvocationHandler {
    @Override
    public Object invoke(Object proxy, Method method, Object[] args) {
      handlerCalls.incrementAndGet();
      Throwable t = new Throwable("proxy-frame-walk");
      int n = t.getStackTrace().length;
      return Integer.valueOf(((Integer) args[0]).intValue() * 2 + (n < 0 ? 1 : 0));
    }
  }

  /** 普通静态方法，作为 hook 传给 backupAndHookNative；若代理真被装上钩，它会被调用。
   *  这里主动走栈：一旦代理方法的 entry 被改写成我们的 trampoline，这个 Throwable 的
   *  fillInStackTrace → WalkStack 就会命中"代理方法帧 + 非代理 entry"，落到 ART
   *  OatFile::FindOatClass 的 CHECK(class_def_idx=0xFFFF) → abort（修复前的现场）。 */
  static int hookGreet(int v) {
    hookCalls.incrementAndGet();
    new Throwable("hooked-proxy-walk").getStackTrace();
    return v + 100;
  }

  static void check(boolean cond, String message) {
    if (!cond)
      throw new AssertionError(message);
  }

  public static void test() throws Exception {
    ClassLoader loader = ClassHookProxyTest.class.getClassLoader();
    Greeter greeter = (Greeter) Proxy.newProxyInstance(loader, new Class<?>[]{Greeter.class},
        new WalkingHandler());
    check(greeter.greet(3) == 6, "proxy before hook: " + greeter.greet(3));
    Method proxyMethod = greeter.getClass().getMethod("greet", int.class);
    Method hookMethod = ClassHookProxyTest.class.getDeclaredMethod("hookGreet", int.class);
    check(Proxy.isProxyClass(proxyMethod.getDeclaringClass()), "target must be declared by proxy class");

    /* backupAndHookNative 是 private native（Albatross 的类 hook 底层入口）：
     * 反射直达它，模拟"类 hook / hookMethod 路径把一个代理方法递进来"。 */
    Method nativeEntry = Albatross.class.getDeclaredMethod("backupAndHookNative",
        Object.class, Method.class, Method.class, int.class, int.class);
    nativeEntry.setAccessible(true);
    int result = ((Integer) nativeEntry.invoke(null, proxyMethod, hookMethod, null, 0, 0)).intValue();
    /* 先真调一次代理方法再断言：修复前 result=HOOK_SUCCESS 且 entry 已被改写，这次调用
     * 会经 hook 方法里的 Throwable 走栈落到 class_def_idx=0xFFFF 的 abort（进程级证据）；
     * 修复后被拒绝，调用照常走 InvocationHandler，这里只验证结果。 */
    int observed = greeter.greet(7);
    check(result != HookResult.HOOK_SUCCESS,
        "backupAndHookNative(proxy) must be rejected, got result=" + result
            + " observed=" + observed + " handlerCalls=" + handlerCalls.get()
            + " hookCalls=" + hookCalls.get());
    check(result == HookResult.HOOK_FAIL,
        "backupAndHookNative(proxy) should return HOOK_FAIL, got " + result);
    check(observed == 14, "proxy after rejected hook returned " + observed);

    /* 同一入口族：Albatross.disableMethod(Method) 也接收任意反射方法，会把 entry 改成
     * 零返回/generic JNI trampoline —— 代理方法同样必须拒绝（class_def_idx=0xFFFF 崩溃族）。 */
    check(!Albatross.disableMethod(proxyMethod), "disableMethod(proxy) must be rejected");

    /* 代理方法必须继续走 InvocationHandler（而不是被 hook 方法顶替）；处理器内部每次
     * 调用都构造 Throwable 走栈，证明没有留下 class_def_idx=0xFFFF 且 entry 被改写的帧。 */
    int before = handlerCalls.get();
    for (int i = 0; i < 100; i++)
      check(greeter.greet(i) == i * 2, "proxy after rejected hook: " + greeter.greet(i));
    check(handlerCalls.get() >= before + 100, "proxy handler not called after rejected hook");
    check(hookCalls.get() == 0, "proxy hook must not be installed, hook calls=" + hookCalls.get());
    Throwable t = new Throwable("post-hook-walk");
    check(t.getStackTrace().length > 0, "stack walk after rejected hook failed");
  }
}
