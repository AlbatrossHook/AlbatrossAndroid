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
package qing.albatross.server;

import static qing.albatross.common.Const.ARG_BYTE;
import static qing.albatross.common.Const.ARG_INT;
import static qing.albatross.common.Const.ARG_STR;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Map;

import qing.albatross.core.Albatross;
import qing.albatross.reflection.ReflectUtils;


public class UnixRpcServer extends Thread {


  static {
    isInit = false;
    Albatross.initRpcClass(UnixRpcServer.class);
    initLibrary();
  }


  volatile long serverObj;

  public String socketPath;


  private static volatile boolean isInit;

  public static boolean initLibrary() {
    if (isInit)
      return true;
    try {
      UnixRpcServer.registerCallback(UnixRpcInstance.class.getDeclaredMethod("onNewConnection", long.class, int.class),
          UnixRpcInstance.class.getDeclaredMethod("onConnectionClose", long.class, int.class),
          UnixRpcClientInstance.class.getDeclaredMethod("onClose")
      );
      isInit = true;
      return true;
    } catch (Throwable e) {
      return false;
    }
  }

  static UnixRpcServer create(String socketPath, UnixRpcInstance owner, boolean isAbstract, Class<?>[] apis) {
    if (!isInit) {
      /* 走到这里 = Albatross.initRpcClass(UnixRpcServer.class) 没成功（例如核心 init
       * 返回 false 后调用方仍然 createServer）。以前静默返回 null，现场只剩一句
       * "system client initialization failure"，看不出根因。 */
      Albatross.log("UnixRpcServer.create: rpc class not initialized (initRpcClass skipped?)");
      return null;
    }
    try {
      for (Class<?> api : apis)
        if (!ReflectUtils.isInterfaceOf(owner.getClass(), api)) {
          Albatross.log(owner.getClass() + " is not instance of " + api.getName());
          return null;
        }
      UnixRpcServer server = new UnixRpcServer(socketPath, isAbstract, owner);
      if (server.serverObj > 40960 || server.serverObj < 0) {
        for (Class<?> api : apis) {
          if (!server.registerApi(0, owner, api)) {
            Albatross.log(owner + " register api " + api + " fail");
//            return null;
          }
        }
        owner.setServer(server);
        return server;
      }
      /* serverObj == 0：native 侧 getDefaultUnixServer 拒绝了（默认 server 的
       * userData 已被上一次 init 占用）。此时 native 里 agent 仍被标记为已初始化，
       * 后续 load_dex 会走 refuse-re-init —— 只能重启目标进程。 */
      Albatross.log("UnixRpcServer.create: native createUnixServer returned " + server.serverObj
          + " (agent already initialized in this process; restart it to reload the agent)");
    } catch (Exception e) {
      Albatross.log("Unix Rpc Server create", e);
    }
    return null;
  }

  public UnixRpcServer(String socketPath, boolean isAbstract, Object owner) {
    this.socketPath = socketPath;
    if (socketPath != null && socketPath.length() > 1)
      serverObj = createUnixServer(socketPath, owner, isAbstract);
    else
      serverObj = getDefaultUnixServer(owner);
  }


  public void log(String msg) {

  }


  @Override
  public void run() {
    runUnixServer(serverObj);
    destroyUnixServer(serverObj);
    serverObj = 0;
  }

  private volatile boolean stopping;

  /** 请求服务端循环退出；对象由 server 线程在 run() 返回后自行销毁。 */
  public void shutdown() {
    long obj = serverObj;
    if (!stopping && obj != 0) {
      stopping = true;
      stopUnixServer(obj);
    }
  }

  public void registerApi(Object instance, Class<?> apiInterface) {
    int id = registerInstance(serverObj, instance);
    assert ReflectUtils.isInterfaceOf(instance.getClass(), apiInterface);
    registerApi(id, instance, apiInterface);
  }


  boolean registerApi(int id, Object owner, Class<?> apiInterface) {
    try {
      Map<String, UnixRpcMethodFactory.RpcMethod> rpcMethods = UnixRpcMethodFactory.generateRpcMethods(
          apiInterface);
      for (Map.Entry<String, UnixRpcMethodFactory.RpcMethod> entry : rpcMethods.entrySet()) {
        UnixRpcMethodFactory.RpcMethod rpcMethod = entry.getValue();
        Method method = rpcMethod.method;
        if (method.getAnnotation(Broadcast.class) == null) {
          boolean async = method.getAnnotation(AsyncRpc.class) != null;
          registerMethod(id, serverObj, rpcMethod.getName(), method, rpcMethod.args,
              rpcMethod.ret, async);
        } else {
          Method targetMethod = ReflectUtils.findMethod(owner.getClass(), method.getName(), method.getParameterTypes());
          /* 服务端 @Broadcast 的实现只是"触发点"：native 侧会把它的 quick entry 改成广播 stub，
           * 方法体永远不会执行 —— 必须声明成 native。否则一旦这个方法体被 AOT/JIT 内联进调用方
           * （或调用方早就编好了内联副本），入口改写就被绕过，广播静默不触发；误调用时也只会
           * 静默 return 一个假值。native 声明没有代码可内联，且装钩失败时调用会以
           * UnsatisfiedLinkError 响亮失败。与 UnixRpcClient.registerApi 对订阅回调的检查对称。 */
          if (!Modifier.isNative(targetMethod.getModifiers())) {
            throw new RuntimeException("rpc broadcast method " + rpcMethod.getName()
                + " must be native (it is replaced by the broadcast stub; a Java body may be inlined by AOT/JIT)");
          }
          registerBroadcast(serverObj, rpcMethod.getName(), targetMethod, rpcMethod.args, rpcMethod.ret);
        }
      }
      return true;
    } catch (Exception e) {
      Albatross.log("Unix Rpc Server init fail from " + apiInterface.getName(), e);
      throw new RuntimeException(e);
    }
  }

  static native byte registerMethod(int instanceId, long serverObj, String name, Object method, byte[] args,
      byte retType, boolean async);

  static native byte registerClientMethod(long serverObj, String name, Object method, byte[] args, byte retType);

  static native byte registerBroadcast(long serverObj, String name, Object method, byte[] args, byte retType);

  static native byte registerClientBroadcast(int instanceId, long serverObj, String name, Object method, byte[] args, byte retType);

  static native int registerInstance(long serverObj, Object instance);

  /* 动态 RPC：按 MSG_APIS v2 下发的签名由 Java 侧编码 payload；native 只按名字
   * 查 cmd、发送并把原始响应交回。resultOut[0] = 服务端 result（<0 为错误码，
   * RpcCallException.CALL_FAILED 表示连接失败/方法不存在）。 */
  static native byte[] callClientRpc(long serverObj, String name, byte[] payload, int[] resultOut);

  static native String getApiSign(long serverObj, String name);

  static native int getApiCommand(long serverObj, String name);

  static native int refreshApis(long serverObj);

  static native void stopUnixServer(long serverObj);


  static native long createUnixServer(String path, Object owner, boolean isAbstract);

  static native long createUnixClient(String path, Object owner, boolean isAbstract, boolean isSubscriber);

  static native long getDefaultUnixServer(Object owner);

  static native void destroyUnixServer(long serverObj);

  static native void destroyUnixClient(long serverObj);

  static native boolean runUnixServer(long serverObj);

  private native static int getSubscriberSize(long serverObj);

  private native static int getConnectionSize(long serverObj);

  static native void registerCallback(Method onNewConnection, Method onConnectionClose, Method onClientClose);

  private static native int broadcastMessage(long serverObj, byte cmd, byte[] data, int dataLen);


  public static native Object broadcastWithResult(long serverObj, byte cmd, byte[] data, int dataLen, byte retType);


  public int broadcastMessage(byte cmd, byte[] data, int dataLen) {
    return broadcastMessage(serverObj, cmd, data, dataLen);
  }


  public int getSubscriberSize() {
    long obj = serverObj;
    return obj != 0 ? getSubscriberSize(obj) : 0;
  }

  public byte receiveByte(byte cmd, byte[] data, int dataLen, byte default_value) {
    Object result = broadcastWithResult(serverObj, cmd, data, dataLen, ARG_BYTE);
    if (result == null)
      return default_value;
    return (Byte) result;
  }

  public int receiveInt(byte cmd, byte[] data, int dataLen, int default_value) {
    Object result = broadcastWithResult(serverObj, cmd, data, dataLen, ARG_INT);
    if (result == null)
      return default_value;
    return (Integer) result;
  }

  public String receiveString(byte cmd, byte[] data, int dataLen, String default_value) {
    Object result = broadcastWithResult(serverObj, cmd, data, dataLen, ARG_STR);
    if (result == null)
      return default_value;
    return (String) result;
  }
}
