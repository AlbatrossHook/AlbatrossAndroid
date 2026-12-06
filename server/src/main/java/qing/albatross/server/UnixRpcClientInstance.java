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

public abstract class UnixRpcClientInstance {

  UnixRpcClient client;

  protected abstract Class<?> getApi();

  public UnixRpcClient createClient(String socketPath, boolean isAbstract) {
    Class<?> api = getApi();
    client = UnixRpcClient.create(socketPath, this, isAbstract, api);
    if (client != null) {
      // 同上：线程名不带 API 类名（宿主进程同样可能被扫描线程列表）。
      client.start();
      return client;
    }
    return null;
  }

  public UnixRpcClient createClient(int port) {
    return createClient(port + "", false);
  }

  public void onClose() {
    close();
  }

  public synchronized void close() {
    if (client.messages != null) {
      client.continuable = false;
      client.request(() -> {
      });
    }
  }

  public boolean isClosed() {
    if (client != null && client.messages != null) {
      return client.isClosed();
    }
    return true;
  }

  /** 服务端下发的方法签名（MSG_APIS v2）；未登记返回 null。 */
  public String getApiSignature(String name) {
    return client != null ? client.getApiSignature(name) : null;
  }

  /** 重新拉取方法表（运行期注册的方法刷新后可见）。 */
  public int refreshApis() {
    return client != null ? client.refreshApis() : 0;
  }

  /** 动态调用未声明的方法；见 {@link UnixRpcClient#callDynamic(String, Object...)}。 */
  public Object callDynamic(String name, Object... args) {
    if (client == null)
      throw new RpcCallException(RpcCallException.CALL_FAILED, "rpc client not created");
    return client.callDynamic(name, args);
  }

  /** 显式签名版本的动态调用。 */
  public Object callDynamicWithSignature(String name, String signature, Object... args) {
    if (client == null)
      throw new RpcCallException(RpcCallException.CALL_FAILED, "rpc client not created");
    return client.callDynamicWithSignature(name, signature, args);
  }


}
