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

import qing.albatross.common.Const;
import qing.albatross.core.Albatross;
import qing.albatross.core.CallFrame;
import qing.albatross.core.MethodCallHook;
import qing.albatross.core.MethodHookCallback;
import qing.albatross.nativehook.CModule;
import qing.albatross.nativehook.NativeFunction;

/**
 * Java 方法 hook 的 C 回调面（{@code AlbJavaHook*}，include/albatross.h）端到端验证。
 *
 * <p>靶子方法都在本类里，由一段 <b>CModule 脚本现场编译</b>（tcc）用
 * {@code AlbJavaHookMethod(class, method, signature, ...)} 按名字装钩，回调全在 C 里：
 * 读/改参数、跳过原方法、直接给返回值、主动 {@code invokeOriginal}、设置待抛异常、
 * 以及脚本里用 {@code <jni.h>} 读写 Java 对象（字符串参数/结果）。断言覆盖卸载后恢复
 * 原行为、与 Java 侧 {@code Albatross.hookMethod} 链式叠加。
 */
public class CHookJavaTest {

  private static final int MODE_OVERRIDE = 0;      // 读参 + 改参 + 跳过原方法 + 直接给结果
  private static final int MODE_COUNT = 1;         // 继续执行原方法，enter/leave 计数
  private static final int MODE_OBJECT = 2;        // 对象参数/结果（脚本里用 jni.h 读写）
  private static final int MODE_INVOKE = 3;        // 回调里主动 invokeOriginal
  private static final int MODE_THROW = 4;         // SetThrowable
  private static final int MODE_JNI_THROW = 5;     // 回调里让 JNI 抛异常（不清，交给框架传播）
  private static final int MODE_LONG_DOUBLE = 6;   // long/double 参数与结果

  public static int staticCalls;
  public static int chainCalls;
  static int javaHookEnters;

  public static int targetAdd(int a, int b) {
    staticCalls++;
    return a + b;
  }

  private static int warmTargetAdd(int rounds) {
    int sum = 0;
    for (int i = 0; i < rounds; i++)
      sum += targetAdd(1, 1);
    return sum;
  }

  public int targetDouble(int x) {
    return x * 2;
  }

  public static String targetGreet(String name) {
    return "orig:" + name;
  }

  public static void targetFill(int[] out) {
    out[0] = 99;
  }

  public static long targetLongDouble(long v, double d) {
    return v + (long) d;
  }

  public static int targetChain(int v) {
    chainCalls++;
    return v + 1;
  }

  /** 主动调用 Java 用例的靶子：CModule 在自建 pthread 上按名字调它。 */
  public static int callTag() {
    return 4242;
  }

  /** 重载：signature == NULL 时必须报 ERR_AMBIGUOUS。 */
  public static int targetOver(int v) {
    return v;
  }

  public static int targetOver(String v) {
    return v == null ? 0 : v.length();
  }

  /** native 方法：C 回调面不支持（走 AlbatrossHookTailReplace 那条路线）。声明不调用。 */
  public static native int targetNative();

  public static void targetThrow() {
    throw new IllegalStateException("orig");
  }

  private static final String SOURCE =
      "#include <albatross.h>\n"
          + "#include <jni.h>\n"
          + "static long long g_id;\n"
          + "static long long g_id2;\n"
          + "static long long g_probe_id;\n"
          + "static int g_enter, g_leave;\n"
          + "static int g_last_a, g_last_b;\n"
          + "static long long g_last_long;\n"
          + "static double g_last_double;\n"
          + "static int g_invoke_rc = -99;\n"
          + "static int g_this_nonnull;\n"
          + "static char g_seen[128];\n"
          + "static long long g_last_obj;\n"
          /* 模式 0：读参 → 改参 → 跳过原方法 → 直接给 int 结果 */
          + "static int enter_override(AlbJavaCallFrame *f, void *ud) {\n"
          + "  (void) ud;\n"
          + "  g_enter++;\n"
          + "  g_last_a = AlbJavaCallFrameGetParamInt(f, 0);\n"
          + "  g_last_b = AlbJavaCallFrameGetParamInt(f, 1);\n"
          + "  AlbJavaCallFrameSetParamInt(f, 1, 100);\n"
          + "  AlbJavaCallFrameSetResultInt(f, 4242);\n"
          + "  return 0;\n"
          + "}\n"
          /* 模式 1：只计数，继续执行原方法 */
          + "static int enter_count(AlbJavaCallFrame *f, void *ud) {\n"
          + "  (void) ud;\n"
          + "  g_enter++;\n"
          + "  g_this_nonnull = AlbJavaCallFrameGetThis(f) != 0;\n"
          + "  return 1;\n"
          + "}\n"
          + "static void leave_count(AlbJavaCallFrame *f, void *ud) {\n"
          + "  (void) f;\n"
          + "  (void) ud;\n"
          + "  g_leave++;\n"
          + "}\n"
          /* 模式 2：对象参数/结果——脚本侧用 jni.h 读字符串、造新字符串 */
          + "static int enter_object(AlbJavaCallFrame *f, void *ud) {\n"
          + "  JNIEnv *env = (JNIEnv *) AlbJavaCallFrameGetEnv(f);\n"
          + "  jstring arg = (jstring) AlbJavaCallFrameGetParamObject(f, 0);\n"
          + "  (void) ud;\n"
          + "  g_enter++;\n"
          + "  g_last_obj = (long long) (unsigned long) arg;\n"
          + "  AlbLog(\"CHookJavaTest\", \"mode2 env=%p arg=%p pc=%d static=%d\",\n"
          + "      (void *) env, (void *) arg, AlbJavaCallFrameGetParamCount(f),\n"
          + "      AlbJavaCallFrameIsStatic(f));\n"
          + "  if (arg != 0) {\n"
          + "    const char *utf = (*env)->GetStringUTFChars(env, arg, 0);\n"
          + "    if (utf != 0) {\n"
          + "      int i = 0;\n"
          + "      while (utf[i] != 0 && i < (int) sizeof(g_seen) - 1) {\n"
          + "        g_seen[i] = utf[i];\n"
          + "        i++;\n"
          + "      }\n"
          + "      g_seen[i] = 0;\n"
          + "      (*env)->ReleaseStringUTFChars(env, arg, utf);\n"
          + "    }\n"
          + "  }\n"
          + "  AlbJavaCallFrameSetResultObject(f, (*env)->NewStringUTF(env, \"from-c\"));\n"
          + "  return 0;\n"
          + "}\n"
          /* 模式 3：回调里主动执行原方法（直通，不重入 hook） */
          + "static int enter_invoke(AlbJavaCallFrame *f, void *ud) {\n"
          + "  (void) ud;\n"
          + "  g_enter++;\n"
          + "  g_invoke_rc = AlbJavaCallFrameInvokeOriginal(f);\n"
          + "  return 0;\n"
          + "}\n"
          /* 模式 4：SetThrowable（用 JNI 造 RuntimeException） */
          + "static int enter_throw(AlbJavaCallFrame *f, void *ud) {\n"
          + "  JNIEnv *env = (JNIEnv *) AlbJavaCallFrameGetEnv(f);\n"
          + "  (void) ud;\n"
          + "  g_enter++;\n"
          + "  {\n"
          + "    jclass cls = (*env)->FindClass(env, \"java/lang/RuntimeException\");\n"
          + "    if (cls != 0) {\n"
          + "      jmethodID ctor = (*env)->GetMethodID(env, cls, \"<init>\",\n"
          + "          \"(Ljava/lang/String;)V\");\n"
          + "      if (ctor != 0) {\n"
          + "        jstring msg = (*env)->NewStringUTF(env, \"from-c-throw\");\n"
          + "        jobject ex = (*env)->NewObject(env, cls, ctor, msg);\n"
          + "        if (msg != 0) (*env)->DeleteLocalRef(env, msg);\n"
          + "        if (ex != 0) AlbJavaCallFrameSetThrowable(f, ex);\n"
          + "      }\n"
          + "      (*env)->DeleteLocalRef(env, cls);\n"
          + "    }\n"
          + "  }\n"
          + "  (*env)->ExceptionClear(env);\n"
          + "  return 0;\n"
          + "}\n"
          /* 模式 5：回调里让 JNI 抛异常且不清理 → 框架捕获后传播给调用方 */
          + "static int enter_jni_throw(AlbJavaCallFrame *f, void *ud) {\n"
          + "  JNIEnv *env = (JNIEnv *) AlbJavaCallFrameGetEnv(f);\n"
          + "  (void) ud;\n"
          + "  g_enter++;\n"
          + "  (*env)->FindClass(env, \"no/such/CHookJavaTest\");\n"
          + "  return 1;\n"
          + "}\n"
          /* 模式 6：long/double 参数与结果 */
          + "static int enter_long(AlbJavaCallFrame *f, void *ud) {\n"
          + "  (void) ud;\n"
          + "  g_enter++;\n"
          + "  g_last_long = AlbJavaCallFrameGetParamLong(f, 0);\n"
          + "  g_last_double = AlbJavaCallFrameGetParamDouble(f, 1);\n"
          + "  AlbJavaCallFrameSetResultLong(f, 777);\n"
          + "  return 0;\n"
          + "}\n"
          + "int alb_install(const char *cls, const char *name, const char *sig, int mode) {\n"
          + "  AlbJavaHookCallback cb;\n"
          + "  AlbJavaHookOptions opt;\n"
          + "  cb.on_enter = 0;\n"
          + "  cb.on_leave = 0;\n"
          + "  if (mode == 0) cb.on_enter = enter_override;\n"
          + "  else if (mode == 1) { cb.on_enter = enter_count; cb.on_leave = leave_count; }\n"
          + "  else if (mode == 2) cb.on_enter = enter_object;\n"
          + "  else if (mode == 3) cb.on_enter = enter_invoke;\n"
          + "  else if (mode == 4) cb.on_enter = enter_throw;\n"
          + "  else if (mode == 5) cb.on_enter = enter_jni_throw;\n"
          + "  else if (mode == 6) cb.on_enter = enter_long;\n"
          + "  else return (int) ALB_JAVA_HOOK_ERR_ARG;\n"
          + "  opt.size = sizeof(opt);\n"
          + "  opt.class_name = cls;\n"
          + "  opt.method_name = name;\n"
          + "  opt.signature = sig;\n"
          + "  opt.class_loader = 0;\n"
          + "  opt.callback = &cb;\n"
          + "  opt.user_data = 0;\n"
          + "  opt.flags = 0;\n"
          + "  g_id = AlbJavaHookMethod(&opt);\n"
          + "  return g_id > 0 ? 0 : (int) g_id;\n"
          + "}\n"
          /* 模式 7：原方法照跑，on_leave 覆盖结果 */
          + "static int enter_proceed(AlbJavaCallFrame *f, void *ud) {\n"
          + "  (void) f;\n"
          + "  (void) ud;\n"
          + "  g_enter++;\n"
          + "  return 1;\n"
          + "}\n"
          + "static void leave_override(AlbJavaCallFrame *f, void *ud) {\n"
          + "  (void) ud;\n"
          + "  g_leave++;\n"
          + "  AlbJavaCallFrameSetResultInt(f, 9999);\n"
          + "}\n"
          /* 按反射 Member 装钩（C++ 插件常走这条：自己拿 jmethodID → ToReflectedMethod） */
          + "int alb_install_member(const char *cls, const char *name, const char *sig,\n"
          + "    int is_static, int mode) {\n"
          + "  JNIEnv *env = (JNIEnv *) get_current_jniEnv();\n"
          + "  jclass c;\n"
          + "  jmethodID mid;\n"
          + "  jobject m;\n"
          + "  AlbJavaHookCallback cb;\n"
          + "  if (env == 0) return (int) ALB_JAVA_HOOK_ERR_NO_VM;\n"
          + "  c = (*env)->FindClass(env, cls);\n"
          + "  if (c == 0) { (*env)->ExceptionClear(env); return (int) ALB_JAVA_HOOK_ERR_CLASS; }\n"
          + "  mid = is_static ? (*env)->GetStaticMethodID(env, c, name, sig)\n"
          + "                  : (*env)->GetMethodID(env, c, name, sig);\n"
          + "  if (mid == 0) {\n"
          + "    (*env)->ExceptionClear(env);\n"
          + "    (*env)->DeleteLocalRef(env, c);\n"
          + "    return (int) ALB_JAVA_HOOK_ERR_METHOD;\n"
          + "  }\n"
          + "  m = (*env)->ToReflectedMethod(env, c, mid, is_static ? JNI_TRUE : JNI_FALSE);\n"
          + "  (*env)->DeleteLocalRef(env, c);\n"
          + "  if (m == 0) { (*env)->ExceptionClear(env); return (int) ALB_JAVA_HOOK_ERR_METHOD; }\n"
          + "  cb.on_enter = mode == 7 ? enter_proceed : enter_count;\n"
          + "  cb.on_leave = mode == 7 ? leave_override : leave_count;\n"
          + "  g_id2 = AlbJavaHookMember(m, &cb, 0, 0);\n"
          + "  (*env)->DeleteLocalRef(env, m);\n"
          + "  return g_id2 > 0 ? 0 : (int) g_id2;\n"
          + "}\n"
          + "int alb_unhook2(void) { return AlbJavaUnhook(g_id2); }\n"
          /* 错误码探针：原样把错误码带回 Java（成功返回 0，id 存在 g_probe_id） */
          + "int alb_probe(const char *cls, const char *name, const char *sig, int flags) {\n"
          + "  AlbJavaHookCallback cb;\n"
          + "  AlbJavaHookOptions opt;\n"
          + "  cb.on_enter = enter_proceed;\n"
          + "  cb.on_leave = 0;\n"
          + "  opt.size = sizeof(opt);\n"
          + "  opt.class_name = cls;\n"
          + "  opt.method_name = name;\n"
          + "  opt.signature = sig;\n"
          + "  opt.class_loader = 0;\n"
          + "  opt.callback = &cb;\n"
          + "  opt.user_data = 0;\n"
          + "  opt.flags = (unsigned int) flags;\n"
          + "  g_probe_id = AlbJavaHookMethod(&opt);\n"
          + "  return g_probe_id > 0 ? 0 : (int) g_probe_id;\n"
          + "}\n"
          + "int alb_probe_unhook(void) { return AlbJavaUnhook(g_probe_id); }\n"
          /* ---- 主动调用 Java：自建 pthread（非 Java 线程）→ AlbJavaCall → detach ---- */
          + "static const char *g_call_cls;\n"
          + "static int g_call_rc, g_call_value;\n"
          + "static int g_call_env_null_before, g_call_env_null_after;\n"
          /* 包装给的 env 上按名字拿 app 自己的类（裸 FindClass 在 native 线程上看不到） */
          + "static int call_job(void *env_ptr, void *ud) {\n"
          + "  JNIEnv *env = (JNIEnv *) env_ptr;\n"
          + "  jclass c = (jclass) AlbJavaFindClass(env, g_call_cls);\n"
          + "  jmethodID m;\n"
          + "  if (c == 0) return -1;\n"
          + "  m = (*env)->GetStaticMethodID(env, c, \"callTag\", \"()I\");\n"
          + "  if (m == 0) { (*env)->DeleteLocalRef(env, c); return -2; }\n"
          + "  *(int *) ud = (int) (*env)->CallStaticIntMethod(env, c, m);\n"
          + "  (*env)->DeleteLocalRef(env, c);\n"
          + "  return 0;\n"
          + "}\n"
          + "static void *call_thread(void *arg) {\n"
          + "  int value = 0;\n"
          + "  (void) arg;\n"
          + "  g_call_env_null_before = get_current_jniEnv() == 0;\n"
          + "  g_call_rc = AlbJavaCall(call_job, &value);\n"
          + "  g_call_value = value;\n"
          + "  g_call_env_null_after = get_current_jniEnv() == 0;\n"
          + "  return 0;\n"
          + "}\n"
          /* 返回 callTag() 的值；包装/attach/detach 出问题用负数区分。 */
          + "int alb_call_from_thread(const char *cls) {\n"
          + "  pthread_t t;\n"
          + "  g_call_cls = cls;\n"
          + "  g_call_rc = -99;\n"
          + "  g_call_value = 0;\n"
          + "  g_call_env_null_before = 0;\n"
          + "  g_call_env_null_after = 0;\n"
          + "  if (pthread_create(&t, 0, call_thread, 0) != 0) return -98;\n"
          + "  pthread_join(t, 0);\n"
          + "  if (g_call_rc != 0) return g_call_rc;\n"
          + "  if (!g_call_env_null_before) return -97;   /* 新线程不该已 attach */\n"
          + "  if (!g_call_env_null_after) return -96;    /* 返回后必须已 detach */\n"
          + "  return g_call_value;\n"
          + "}\n"
          + "int alb_unhook_all(void) { return AlbJavaUnhookAll(); }\n"
          + "int alb_unhook(void) { return AlbJavaUnhook(g_id); }\n"
          + "int alb_enter(void) { return g_enter; }\n"
          + "int alb_leave(void) { return g_leave; }\n"
          + "int alb_last_a(void) { return g_last_a; }\n"
          + "int alb_last_b(void) { return g_last_b; }\n"
          + "int alb_this_nonnull(void) { return g_this_nonnull; }\n"
          + "int alb_invoke_rc(void) { return g_invoke_rc; }\n"
          + "long long alb_last_long(void) { return g_last_long; }\n"
          + "double alb_last_double(void) { return g_last_double; }\n"
          + "const char *alb_seen(void) { return g_seen; }\n"
          + "long long alb_last_obj(void) { return g_last_obj; }\n";

  private static final int ALB_ERR_ARG = -1;
  private static final int ALB_ERR_CLASS = -3;
  private static final int ALB_ERR_METHOD = -4;
  private static final int ALB_ERR_AMBIGUOUS = -5;
  private static final int ALB_ERR_UNSUPPORTED = -6;
  private static final int FLAG_NO_INLINE_PREVENT = 1;
  private static final int FLAG_NO_LOCAL_FRAME = 4;

  private static String selfClass() {
    return CHookJavaTest.class.getName().replace('.', '/');
  }

  static void check(boolean cond, String what) {
    if (!cond)
      throw new IllegalStateException("CHookJavaTest failed: " + what);
  }

  private static int install(CModule module, String method, String signature, int mode) {
    NativeFunction fn = module.getFunction("alb_install", Const.ARG_INT, Const.ARG_STR,
        Const.ARG_STR, Const.ARG_STR, Const.ARG_INT);
    return (Integer) fn.call(CHookJavaTest.class.getName().replace('.', '/'), method, signature,
        mode);
  }

  private static int callInt(CModule module, String symbol) {
    return (Integer) module.getFunction(symbol, Const.ARG_INT).call();
  }

  /** 按名字装钩并原样带回错误码（成功 = 0，id 留在脚本里）。 */
  private static int probeRaw(CModule module, String className, String method,
      String signature, int flags) {
    return (Integer) module.getFunction("alb_probe", Const.ARG_INT, Const.ARG_STR,
        Const.ARG_STR, Const.ARG_STR, Const.ARG_INT)
        .call(className, method, signature, flags);
  }

  private static int probe(CModule module, String method, String signature, int flags) {
    return probeRaw(module, selfClass(), method, signature, flags);
  }

  private static int unhookProbe(CModule module) {
    return (Integer) module.getFunction("alb_probe_unhook", Const.ARG_INT).call();
  }

  /** 走 AlbJavaHookMember（脚本自己 FindClass + Get(Static)MethodID + ToReflectedMethod）。 */
  private static int installMember(CModule module, String method, String signature,
      boolean isStatic, int mode) {
    return (Integer) module.getFunction("alb_install_member", Const.ARG_INT, Const.ARG_STR,
        Const.ARG_STR, Const.ARG_STR, Const.ARG_INT, Const.ARG_INT)
        .call(selfClass(), method, signature, isStatic ? 1 : 0, mode);
  }

  private static int unhook2(CModule module) {
    return (Integer) module.getFunction("alb_unhook2", Const.ARG_INT).call();
  }

  private static int unhookAll(CModule module) {
    return (Integer) module.getFunction("alb_unhook_all", Const.ARG_INT).call();
  }

  public static void test() {
    CModule module = CModule.compile(SOURCE);
    try {
      unwatchedHelper(module);
    } finally {
      // 回调代码在 CModule 的代码页里：必须先把 hook 全摘掉再 close
      module.getFunction("alb_unhook", Const.ARG_INT).call();
      module.close();
    }
  }

  private static void unwatchedHelper(CModule module) {
    TestRunner.run("overrideInt", () -> {
      check(install(module, "targetAdd", "(II)I", MODE_OVERRIDE) == 0, "install");
      check(callInt(module, "alb_enter") == 0, "enter reset");
      staticCalls = 0;
      int result = targetAdd(3, 4);
      check(result == 4242, "C 回调直接给了返回值，实际 " + result);
      check(staticCalls == 0, "原方法应被跳过");
      check(callInt(module, "alb_last_a") == 3 && callInt(module, "alb_last_b") == 4,
          "回调读到的参数");
      check(module.getFunction("alb_unhook", Const.ARG_INT).call().equals(0), "unhook");
      check(targetAdd(3, 4) == 7, "卸载后恢复原行为");
    });

    TestRunner.run("instanceAndLeave", () -> {
      CHookJavaTest instance = new CHookJavaTest();
      check(install(module, "targetDouble", "(I)I", MODE_COUNT) == 0, "install");
      int before = callInt(module, "alb_enter");
      check(instance.targetDouble(21) == 42, "原方法结果不变");
      check(callInt(module, "alb_enter") == before + 1, "enter 命中");
      check(callInt(module, "alb_leave") >= 1, "leave 命中");
      check(callInt(module, "alb_this_nonnull") == 1, "实例方法能拿到 this");
      check(module.getFunction("alb_unhook", Const.ARG_INT).call().equals(0), "unhook");
    });

    TestRunner.run("objectParamAndResult", () -> {
      check(install(module, "targetGreet", "(Ljava/lang/String;)Ljava/lang/String;",
          MODE_OBJECT) == 0, "install");
      Object result = targetGreet("alice");
      check("from-c".equals(result), "C 侧造的对象结果，实际 " + result);
      Object seen = module.getFunction("alb_seen", Const.ARG_STR).call();
      Object lastObj = module.getFunction("alb_last_obj", Const.ARG_LONG).call();
      check("alice".equals(seen), "脚本用 jni.h 读到了字符串参数，实际 seen=" + seen
          + " obj=0x" + Long.toHexString((Long) lastObj));
      check(module.getFunction("alb_unhook", Const.ARG_INT).call().equals(0), "unhook");
      check("orig:bob".equals(targetGreet("bob")), "卸载后恢复");
    });

    TestRunner.run("invokeOriginal", () -> {
      check(install(module, "targetAdd", "(II)I", MODE_INVOKE) == 0, "install");
      staticCalls = 0;
      int result = targetAdd(5, 6);
      check(callInt(module, "alb_invoke_rc") == 0, "invokeOriginal 成功");
      check(result == 11, "拿到原方法结果，实际 " + result);
      check(staticCalls == 1, "原方法只执行一次（直通不重入 hook）");
      check(module.getFunction("alb_unhook", Const.ARG_INT).call().equals(0), "unhook");
    });

    TestRunner.run("longAndDouble", () -> {
      check(install(module, "targetLongDouble", "(JD)J", MODE_LONG_DOUBLE) == 0, "install");
      long result = targetLongDouble(1234567890123L, 2.5);
      check(result == 777, "C 结果覆盖，实际 " + result);
      check(((Long) module.getFunction("alb_last_long", Const.ARG_LONG).call())
          == 1234567890123L, "long 参数");
      check(((Double) module.getFunction("alb_last_double", Const.ARG_DOUBLE).call()) == 2.5,
          "double 参数");
      check(module.getFunction("alb_unhook", Const.ARG_INT).call().equals(0), "unhook");
    });

    TestRunner.run("skipVoid", () -> {
      check(install(module, "targetFill", "([I)V", MODE_THROW) == 0, "install");
      int[] out = new int[]{0};
      boolean threw = false;
      try {
        targetFill(out);
      } catch (RuntimeException e) {
        threw = "from-c-throw".equals(String.valueOf(e.getMessage()));
      }
      check(threw, "SetThrowable 应传播给调用方");
      check(out[0] == 0, "原方法（void）未执行");
      check(module.getFunction("alb_unhook", Const.ARG_INT).call().equals(0), "unhook");
    });

    TestRunner.run("throwableFromJni", () -> {
      check(install(module, "targetThrow", "()V", MODE_JNI_THROW) == 0, "install");
      boolean threw = false;
      try {
        targetThrow();
      } catch (Throwable t) {
        threw = true;
      }
      check(threw, "C 回调里 JNI 的 pending 异常应被框架捕获并传播");
      check(module.getFunction("alb_unhook", Const.ARG_INT).call().equals(0), "unhook");
      boolean original = false;
      try {
        targetThrow();
      } catch (IllegalStateException e) {
        original = "orig".equals(e.getMessage());
      }
      check(original, "卸载后原方法自己的异常");
    });

    TestRunner.run("chainWithJavaHook", () -> {
      Method target = CHookJavaTest.class.getDeclaredMethod("targetChain", int.class);
      chainCalls = 0;
      javaHookEnters = 0;
      MethodCallHook handle = Albatross.hookMethod(target, new MethodHookCallback() {
        @Override
        public boolean beforeCall(CallFrame frame) {
          javaHookEnters++;
          return true;
        }
      });
      check(handle != null, "Java hook 安装");
      check(install(module, "targetChain", "(I)I", MODE_COUNT) == 0, "C hook 安装");
      int result = targetChain(41);
      check(result == 42, "链式两层后原方法结果不变，实际 " + result);
      check(chainCalls == 1, "原方法只跑一次");
      check(javaHookEnters == 1, "Java hook 在 C hook 下层仍执行，实际 " + javaHookEnters);
      check(module.getFunction("alb_unhook", Const.ARG_INT).call().equals(0), "C unhook");
      handle.unHook();
    });

    TestRunner.run("leaveOverride", () -> {
      check(installMember(module, "targetAdd", "(II)I", true, 7) == 0, "install member mode7");
      staticCalls = 0;
      int r = targetAdd(5, 6);
      check(r == 9999, "on_leave 覆盖结果，实际 " + r);
      check(staticCalls == 1, "原方法执行了一次");
      check(unhook2(module) == 0, "unhook");
    });

    TestRunner.run("memberPath", () -> {
      chainCalls = 0;
      check(installMember(module, "targetChain", "(I)I", true, 1) == 0, "按 Member 装钩");
      check(targetChain(41) == 42, "结果不变");
      check(chainCalls == 1, "原方法执行");
      check(unhook2(module) == 0, "unhook");
      // 新语义：重复卸载 / 非本 API 的 id 一律拒绝，不解引用已释放的 record
      check(unhook2(module) == ALB_ERR_ARG, "重复卸载被拒");
    });

    TestRunner.run("uniqueName", () -> {
      check(probe(module, "targetLongDouble", null, 0) == 0, "按唯一名装钩（signature=NULL）");
      check(targetLongDouble(1L, 2.0) == 3, "原方法照常执行");
      check(unhookProbe(module) == 0, "unhook");
    });

    TestRunner.run("errorCodes", () -> {
      check(probeRaw(module, "no/such/Class", "x", "()V", 0) == ALB_ERR_CLASS, "ERR_CLASS");
      check(probe(module, "noSuchMethodHere", "()V", 0) == ALB_ERR_METHOD, "ERR_METHOD");
      check(probe(module, "targetOver", null, 0) == ALB_ERR_AMBIGUOUS, "ERR_AMBIGUOUS");
      check(probe(module, "targetNative", "()I", 0) == ALB_ERR_UNSUPPORTED, "ERR_UNSUPPORTED");
      check(probe(module, "targetAdd", "(II)I", FLAG_NO_INLINE_PREVENT) == 0, "flag 可用");
      check(unhookProbe(module) == 0, "unhook");
    });

    TestRunner.run("callJavaFromNativeThread", () -> {
      // 非 Java 线程主动调 Java：AlbJavaCall 负责 attach/detach，AlbJavaFindClass 负责
      // 在"没有 Java 帧"的线程上按名字拿 app 自己的类（裸 FindClass 只看 boot 类）。
      // 脚本里自建 pthread，所以这条路径与 cmodule_run/RPC handler 的线程形态一致。
      int got = (Integer) module.getFunction("alb_call_from_thread", Const.ARG_INT, Const.ARG_STR)
          .call(selfClass());
      check(got == 4242, "CModule 从非 Java 线程调 callTag()，实际 " + got
          + "（负值 = 包装/attach/detach 失败码）");
    });

    TestRunner.run("unhookAll", () -> {
      check(probe(module, "targetAdd", "(II)I", 0) == 0, "第一个 C hook");
      check(install(module, "targetDouble", "(I)I", MODE_COUNT) == 0, "第二个 C hook");
      check(unhookAll(module) == 2, "AlbJavaUnhookAll 应卸掉 2 个");
      staticCalls = 0;
      check(targetAdd(2, 3) == 5 && staticCalls == 1, "第一个已恢复");
      check(new CHookJavaTest().targetDouble(4) == 8, "第二个已恢复");
      check(unhookAll(module) == 0, "再调一次没有可卸的");
      check(unhookProbe(module) == ALB_ERR_ARG, "id 已失效");
    });

    TestRunner.run("hookCost", () -> {
      // 同靶子三种形态的每调用开销：裸调用 / Java 回调 / C 回调（含 NO_LOCAL_FRAME）。
      // 只为量化与留档（断言只查功能不变，不做时间断言，避免设备抖动假红）。
      Method target = CHookJavaTest.class.getDeclaredMethod("targetAdd", int.class, int.class);
      final int n = 100000;
      long sink = 0;   // 200k×(2e5) 会溢出 int
      for (int i = 0; i < 50000; i++)
        sink += targetAdd(i, 1);
      long t0 = System.nanoTime();
      for (int i = 0; i < n; i++)
        sink += targetAdd(i, 1);
      long base = System.nanoTime() - t0;

      MethodCallHook handle = Albatross.hookMethod(target, new MethodHookCallback() {
        @Override
        public boolean beforeCall(CallFrame frame) {
          return true;
        }
      });
      check(handle != null, "Java hook 安装");
      long t1 = System.nanoTime();
      for (int i = 0; i < n; i++)
        sink += targetAdd(i, 1);
      long java = System.nanoTime() - t1;
      handle.unHook();

      check(probe(module, "targetAdd", "(II)I", 0) == 0, "C hook 安装");
      long t2 = System.nanoTime();
      for (int i = 0; i < n; i++)
        sink += targetAdd(i, 1);
      long c = System.nanoTime() - t2;
      check(unhookProbe(module) == 0, "C unhook");

      check(probe(module, "targetAdd", "(II)I", FLAG_NO_LOCAL_FRAME) == 0, "C hook(NF) 安装");
      long t3 = System.nanoTime();
      for (int i = 0; i < n; i++)
        sink += targetAdd(i, 1);
      long cnf = System.nanoTime() - t3;
      check(unhookProbe(module) == 0, "C unhook(NF)");

      check(sink > 0, "结果仍正常");
      TestRunner.progress(String.format(
          "[perf] ns/call base=%d java-hook=%d c-hook=%d c-hook-no-frame=%d",
          base / n, java / n, c / n, cnf / n));
    });

    TestRunner.run("hotMethodStillHooked", () -> {
      // 先在独立调用方里跑到 JIT 编译（-Xint 下等价于解释执行很多次），再装钩并重入该调用方：
      // 验证装钩后的入口替换对已编译目标与已内联调用方均生效（不要把循环和装钩后调用写在
      // 同一个 lambda 里：API 28 OSR 会把后续 targetAdd 内联进当前仍在栈上的 OSR 帧，
      // decompileMethod 无法撤销当前正在执行的 OSR 帧）。
      int sum = warmTargetAdd(20000);
      check(sum == 40000, "预热结果");
      check(install(module, "targetAdd", "(II)I", MODE_OVERRIDE) == 0, "install");
      check(warmTargetAdd(1) == 4242, "热方法装钩后命中 C 回调");
      check(module.getFunction("alb_unhook", Const.ARG_INT).call().equals(0), "unhook");
      check(warmTargetAdd(1) == 2, "卸载后恢复");
    });
  }
}
