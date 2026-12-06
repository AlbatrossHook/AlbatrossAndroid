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

import static qing.albatross.common.Const.ARG_VOID;
import static qing.albatross.server.UnixRpcServer.createUnixClient;
import static qing.albatross.server.UnixRpcServer.destroyUnixClient;
import static qing.albatross.server.UnixRpcServer.registerClientBroadcast;
import static qing.albatross.server.UnixRpcServer.registerClientMethod;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;

import qing.albatross.core.Albatross;
import qing.albatross.reflection.ReflectUtils;


public class UnixRpcClient extends Thread {


  volatile long serverObj;
  long subscriberObj;

  public String socketPath;


  static UnixRpcClient create(String socketPath, UnixRpcClientInstance owner, boolean isAbstract, Class<?> api) {
    try {
      if (!ReflectUtils.isInterfaceOf(owner.getClass(), api)) {
        Albatross.log(owner.getClass() + " is not instance of " + api.getName());
        return null;
      }
      UnixRpcClient client = new UnixRpcClient(socketPath, isAbstract, owner);
      if (client.serverObj > 40960 || client.serverObj < 0) {
        client.subscriberObj = createUnixClient(socketPath, owner, isAbstract, true);
        if (client.registerApi(0, owner, api)) {
          return client;
        } else {
          destroyUnixClient(client.serverObj);
          destroyUnixClient(client.subscriberObj);
        }
      }
    } catch (Exception e) {
      Albatross.log("Unix Rpc client create fail", e);
    }
    return null;
  }

  LinkedBlockingQueue<Runnable> messages;
  public boolean continuable = true;

  public UnixRpcClient(String socketPath, boolean isAbstract, Object owner) {
    this.socketPath = socketPath;
    serverObj = createUnixClient(socketPath, owner, isAbstract, false);
    messages = new LinkedBlockingQueue<>(1000);
  }

  public void request(Runnable run) {
    try {
      messages.put(run);
    } catch (InterruptedException e) {
      throw new RuntimeException(e);
    }
  }


  @Override
  public void run() {
    while (continuable) {
      try {
        Runnable task = messages.take();
        task.run();
      } catch (Exception ignored) {
      }
    }
    messages = null;
    if (serverObj != 0) {
      destroyUnixClient(serverObj);
      serverObj = 0;
    }
    if (subscriberObj != 0) {
      destroyUnixClient(subscriberObj);
      subscriberObj = 0;
    }
  }

  public boolean isClosed() {
    return serverObj == 0;
  }


  public boolean registerApi(int id, Object owner, Class<?> apiInterface) {
    try {
      Map<String, UnixRpcMethodFactory.RpcMethod> rpcMethods = UnixRpcMethodFactory.generateRpcMethods(
          apiInterface);
      for (Map.Entry<String, UnixRpcMethodFactory.RpcMethod> entry : rpcMethods.entrySet()) {
        UnixRpcMethodFactory.RpcMethod rpcMethod = entry.getValue();
        Method method = rpcMethod.method;
        String rpcMethodName = rpcMethod.getName();
        Method targetMethod = ReflectUtils.findMethod(owner.getClass(), method.getName(), method.getParameterTypes());
        if (method.getAnnotation(Broadcast.class) == null) {
          /* 客户端这些方法也是 stub：native 侧把 quick entry 改成"发请求给服务端"的 stub，
           * 方法体永远不会执行。必须声明 native —— 否则方法体（通常是 return 0/null）一旦被
           * AOT/JIT 内联进调用方，本地调用就绕过 stub、静默不发请求；声明 native 没有可内联的
           * 代码，且装钩失败时以 UnsatisfiedLinkError 响亮失败。 */
          if (!Modifier.isNative(targetMethod.getModifiers())) {
            throw new RuntimeException("rpc client method " + rpcMethodName
                + " must be native (it is replaced by the request stub; a Java body may be inlined by AOT/JIT)");
          }
          byte cmd = registerClientMethod(serverObj, rpcMethodName, targetMethod, rpcMethod.args, rpcMethod.ret);
          if (cmd == 0) {
            // 服务端 API 列表里没有这个方法（常见原因：MSG_APIS 响应被截断、客户端/服务端版本不匹配）。
            // native 方法不会被替换成 RPC stub，一调用就是 UnsatisfiedLinkError，而调用方经常
            // catch 掉只留一行堆栈。这里留下稳定判据，测试脚本按 "rpc method missing on server" 断言。
            Albatross.log("rpc method missing on server: " + apiInterface.getName() + "." + rpcMethodName);
          }
        } else {
          if (Modifier.isNative(targetMethod.getModifiers())) {
            throw new RuntimeException("rpc broadcast method " + rpcMethodName + " should not be native");
          }
          registerClientBroadcast(id, subscriberObj, rpcMethodName, targetMethod, rpcMethod.args, rpcMethod.ret);
        }
      }
      return true;
    } catch (Exception e) {
      Albatross.log("Unix Rpc Client init", e);
      return false;
    }
  }

  /**
   * 服务端为该方法下发的 "ret+args" 签名（MSG_APIS v2）；未登记/老服务端返回 null。
   */
  public String getApiSignature(String name) {
    long obj = serverObj;
    if (obj == 0 || name == null || name.isEmpty())
      return null;
    return UnixRpcServer.getApiSign(obj, name);
  }

  /** 服务端方法表里的 cmd；0 = 方法不存在。用于区分"未知方法"与"未下发签名"。 */
  public int getApiCommand(String name) {
    long obj = serverObj;
    if (obj == 0 || name == null || name.isEmpty())
      return 0;
    return UnixRpcServer.getApiCommand(obj, name);
  }

  /**
   * 重新拉取方法表（运行期新注册的 RPC 只有刷新后 getApiSignature/callDynamic 才可见）。
   * 已有方法只更新签名，不重复注册。
   */
  public int refreshApis() {
    long obj = serverObj;
    return obj != 0 ? UnixRpcServer.refreshApis(obj) : 0;
  }

  /**
   * 调用服务端已注册、但 Java 侧没有接口声明的方法（CModule 脚本自注册、动态注册等）。
   *
   * <p>按服务端 MSG_APIS v2 下发的签名编码位置参数、解码返回值；不需要写接口 /
   * native 方法。方法在连接后才注册时先 {@link #refreshApis()}。参数个数/类型
   * 必须与签名一致。void 返回按声明式 void 的语义处理：只发包、不等响应，返回 null。
   *
   * @throws RpcCallException 方法不存在、连接失败或服务端返回负 result
   * @throws IllegalArgumentException 签名缺失/参数个数或类型不符（发包前）
   */
  public Object callDynamic(String name, Object... args) {
    return callDynamicWithSignature(name, null, args);
  }

  /**
   * 同 {@link #callDynamic(String, Object...)}，但显式指定签名（老服务端/固定
   * handler 未登记 sign 时用；格式 "ret+args"，如 "II" = int f(int)）。
   */
  public Object callDynamicWithSignature(String name, String signature, Object... args) {
    long obj = serverObj;
    if (obj == 0 || isClosed())
      throw new RpcCallException(RpcCallException.CALL_FAILED, "rpc client closed: " + socketPath);
    if (name == null || name.isEmpty())
      throw new IllegalArgumentException("dynamic rpc: empty method name");
    if (signature == null)
      signature = getApiSignature(name);
    if (signature == null || signature.isEmpty()) {
      if (getApiCommand(name) == 0)
        throw new RpcCallException(RpcCallException.NO_HANDLE,
            "dynamic rpc " + name + ": not find register handle");
      throw new RpcCallException(RpcCallException.CALL_FAILED,
          "dynamic rpc " + name + ": server did not report a signature "
              + "(MSG_APIS v2); pass an explicit signature");
    }
    if (signature.charAt(0) == ARG_VOID && getApiSignature(name) == null) {
      // native 侧按注册签名（MSG_APIS v2）判断 void：老服务端没有签名时无法
      // 判断是否会回帧，等下去会挂到 socket 超时。
      throw new RpcCallException(RpcCallException.CALL_FAILED,
          "dynamic rpc " + name + ": void dynamic calls need the server's MSG_APIS v2 signature");
    }
    byte[] payload = DynamicRpcCodec.encode(name, signature, args);
    int[] result = new int[1];
    byte[] reply = UnixRpcServer.callClientRpc(obj, name, payload, result);
    if (result[0] == RpcCallException.CALL_FAILED)
      throw new RpcCallException(RpcCallException.CALL_FAILED,
          "dynamic rpc " + name + ": connection closed");
    if (result[0] < 0) {
      String detail = DynamicRpcCodec.errorDetail(reply);
      throw new RpcCallException(result[0], "dynamic rpc " + name + " failed (" + result[0] + ")"
          + (detail.isEmpty() ? "" : ": " + detail));
    }
    return DynamicRpcCodec.decode(name, signature, result[0], reply);
  }

}
