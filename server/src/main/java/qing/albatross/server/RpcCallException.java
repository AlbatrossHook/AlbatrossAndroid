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

/**
 * Java 侧 RPC 调用失败（动态调用/连接关闭/服务端返回负 result）。
 *
 * <p>code 与 native ServerReturnResult 对齐（NO_HANDLE=-122、HANDLE_EXCEPTION=-121、
 * RPC_SIGN_MISMATCH=-116 等）；CALL_FAILED 是本地连接失败/参数无法获取签名的哨兵。
 */
public class RpcCallException extends RuntimeException {

  /** native 侧约定：连接关闭/发送失败（不是服务端 result code）。 */
  public static final int CALL_FAILED = -1000;

  /** 与服务端 ServerReturnResult 对齐的常用 result code。 */
  public static final int ERR_NO_SUPPORT = -123;
  public static final int NO_HANDLE = -122;
  public static final int HANDLE_EXCEPTION = -121;
  public static final int RPC_SIGN_MISMATCH = -116;

  public final int code;

  public RpcCallException(int code, String message) {
    super(message);
    this.code = code;
  }

  public RpcCallException(int code, String message, Throwable cause) {
    super(message, cause);
    this.code = code;
  }
}
