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

import static qing.albatross.common.Const.ARG_BOOL;
import static qing.albatross.common.Const.ARG_BYTE;
import static qing.albatross.common.Const.ARG_BYTES;
import static qing.albatross.common.Const.ARG_CHAR;
import static qing.albatross.common.Const.ARG_DOUBLE;
import static qing.albatross.common.Const.ARG_FLOAT;
import static qing.albatross.common.Const.ARG_INT;
import static qing.albatross.common.Const.ARG_JSON;
import static qing.albatross.common.Const.ARG_LONG;
import static qing.albatross.common.Const.ARG_SHORT;
import static qing.albatross.common.Const.ARG_STR;
import static qing.albatross.common.Const.ARG_VOID;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Java 侧动态 RPC 的 wire 编解码：按服务端 MSG_APIS v2 下发的 "ret+args"
 * 签名（首字符返回类型）打包位置参数、解码响应 payload。
 *
 * <p>与 python 的 create_dynamic_call_functions / native 动态 handler 使用同一套
 * wire 格式：'I' 4B、'J'/'D' 8B、'S' 2B、'Z'/'B'/'C' 1B、's'/'j' u16+数据+NUL、
 * 'b' i32+数据。字符串按 modified UTF-8（Java GetStringUTFChars/DataOutputStream
 * 的编码，补充平面字符是 CESU-8），与既有 Java 声明式 RPC 一致；解码时若遇到
 * 标准 UTF-8 的 4 字节序列（python 服务端）回退到标准解码。
 *
 * <p>void 返回（'V'）不等待响应：调用方只发包（与声明式 void 一致），解码返回 null。
 * 旧服务端对 void 动态 handler 回的空响应由接收循环按孤儿帧丢弃。
 * 参数仅支持位置参数（签名不带参数名）。
 */
public final class DynamicRpcCodec {

  private static final Object[] EMPTY_ARGS = new Object[0];
  private static final byte[] EMPTY_BYTES = new byte[0];

  private DynamicRpcCodec() {
  }

  public static byte[] encode(String name, String signature, Object... args) {
    if (signature == null || signature.isEmpty())
      throw new IllegalArgumentException("dynamic rpc " + name + ": missing signature");
    if (args == null)
      args = EMPTY_ARGS;
    int argCount = signature.length() - 1;
    if (args.length != argCount)
      throw new IllegalArgumentException("dynamic rpc " + name + ": expects " + argCount
          + " positional argument(s) for signature " + signature + ", got " + args.length);
    Writer out = new Writer();
    for (int i = 0; i < argCount; i++) {
      int type = signature.charAt(i + 1);
      Object arg = args[i];
      switch (type) {
        case ARG_INT:
          out.writeInt(asNumber(name, signature, i, arg).intValue());
          break;
        case ARG_SHORT:
          out.writeShort(asNumber(name, signature, i, arg).shortValue());
          break;
        case ARG_LONG:
          out.writeLong(asNumber(name, signature, i, arg).longValue());
          break;
        case ARG_FLOAT:
          out.writeFloat(asNumber(name, signature, i, arg).floatValue());
          break;
        case ARG_DOUBLE:
          out.writeDouble(asNumber(name, signature, i, arg).doubleValue());
          break;
        case ARG_BOOL:
          out.writeByte(asBoolean(name, signature, i, arg) ? 1 : 0);
          break;
        case ARG_BYTE:
          out.writeByte(asNumber(name, signature, i, arg).byteValue());
          break;
        case ARG_CHAR:
          out.writeByte(asChar(name, signature, i, arg));
          break;
        case ARG_STR:
          out.writeString(asString(name, signature, i, arg));
          break;
        case ARG_JSON:
          out.writeString(asJson(name, signature, i, arg));
          break;
        case ARG_BYTES:
          out.writeBytes(asBytes(name, signature, i, arg));
          break;
        default:
          throw new IllegalArgumentException("dynamic rpc " + name + ": unsupported argument type '"
              + (char) type + "' (arg " + (i + 1) + ") in signature " + signature);
      }
    }
    return out.toByteArray();
  }

  public static Object decode(String name, String signature, int result, byte[] data) {
    if (signature == null || signature.isEmpty())
      throw new IllegalArgumentException("dynamic rpc " + name + ": missing signature");
    Reader in = new Reader(data);
    int type = signature.charAt(0);
    switch (type) {
      case ARG_BOOL:
        return result != 0;
      case ARG_BYTE:
        return (byte) result;
      case ARG_CHAR:
        return (char) (result & 0xff);
      case ARG_INT:
        return in.readInt();
      case ARG_SHORT:
        // readShort() 是 int：显式窄化，否则 return Object 会装箱成 Integer
        return (short) in.readShort();
      case ARG_LONG:
        return in.readLong();
      case ARG_FLOAT:
        return in.readFloat();
      case ARG_DOUBLE:
        return in.readDouble();
      case ARG_STR:
        return in.readString();
      case ARG_JSON:
        // 与 native 动态 handler 的返回一致：JSON 文本，调用方自行解析
        return in.readString();
      case ARG_BYTES:
        return in.readBytes();
      case ARG_VOID:
        return null;
      default:
        throw new IllegalArgumentException("dynamic rpc " + name + ": unsupported return type '"
            + (char) type + "' in signature " + signature);
    }
  }

  /** 服务端错误 payload（方法名/异常堆栈）按 UTF-8 尽力解码，遇 NUL 截断。 */
  public static String errorDetail(byte[] data) {
    if (data == null || data.length == 0)
      return "";
    int end = data.length;
    for (int i = 0; i < data.length; i++) {
      if (data[i] == 0) {
        end = i;
        break;
      }
    }
    return new String(data, 0, end, StandardCharsets.UTF_8);
  }

  private static Number asNumber(String name, String signature, int index, Object arg) {
    if (arg instanceof Number)
      return (Number) arg;
    throw argumentError(name, signature, index, "a Number", arg);
  }

  private static boolean asBoolean(String name, String signature, int index, Object arg) {
    if (arg instanceof Boolean)
      return (Boolean) arg;
    if (arg instanceof Number)
      return ((Number) arg).longValue() != 0;
    throw argumentError(name, signature, index, "a Boolean", arg);
  }

  private static int asChar(String name, String signature, int index, Object arg) {
    if (arg instanceof Character)
      return ((Character) arg).charValue();
    if (arg instanceof Number)
      return ((Number) arg).intValue();
    if (arg instanceof String && ((String) arg).length() == 1)
      return ((String) arg).charAt(0);
    throw argumentError(name, signature, index, "a Character/1-char String", arg);
  }

  private static String asString(String name, String signature, int index, Object arg) {
    if (arg == null || arg instanceof String)
      return (String) arg;
    throw argumentError(name, signature, index, "a String", arg);
  }

  private static String asJson(String name, String signature, int index, Object arg) {
    if (arg == null)
      return "null";
    if (arg instanceof String)
      return (String) arg;
    return JsonFormatter.fmt(arg);
  }

  private static byte[] asBytes(String name, String signature, int index, Object arg) {
    if (arg == null)
      return EMPTY_BYTES;
    if (arg instanceof byte[])
      return (byte[]) arg;
    throw argumentError(name, signature, index, "a byte[]", arg);
  }

  private static IllegalArgumentException argumentError(String name, String signature, int index,
      String expected, Object arg) {
    return new IllegalArgumentException("dynamic rpc " + name + ": argument " + (index + 1)
        + " for signature " + signature + " expects " + expected + ", got "
        + (arg == null ? "null" : arg.getClass().getName()));
  }

  private static final class Writer {
    private final ByteArrayOutputStream out = new ByteArrayOutputStream();

    void writeByte(int value) {
      out.write(value);
    }

    void writeShort(int value) {
      out.write(value);
      out.write(value >>> 8);
    }

    void writeInt(int value) {
      writeShort(value);
      writeShort(value >>> 16);
    }

    void writeLong(long value) {
      writeInt((int) value);
      writeInt((int) (value >>> 32));
    }

    void writeFloat(float value) {
      writeInt(Float.floatToRawIntBits(value));
    }

    void writeDouble(double value) {
      writeLong(Double.doubleToRawLongBits(value));
    }

    void writeBytes(byte[] value) {
      if (value == null || value.length == 0) {
        writeInt(0);
        return;
      }
      writeInt(value.length);
      out.write(value, 0, value.length);
    }

    void writeString(String value) {
      if (value == null || value.isEmpty()) {
        writeShort(0);
        return;
      }
      byte[] bytes = modifiedUtf8(value);
      if (bytes.length > 0xffff) {
        // 与 BuffWriter::putStringWithLen 的长串形式一致：u16=0xffff + 全量 + NUL
        writeShort(0xffff);
        out.write(bytes, 0, bytes.length);
        writeByte(0);
      } else {
        writeShort(bytes.length);
        out.write(bytes, 0, bytes.length);
        writeByte(0);
      }
    }

    byte[] toByteArray() {
      return out.toByteArray();
    }
  }

  private static final class Reader {
    private final byte[] data;
    private int pos;

    Reader(byte[] data) {
      this.data = data == null ? EMPTY_BYTES : data;
    }

    int readByte() {
      check(1);
      return data[pos++] & 0xff;
    }

    int readShort() {
      return readByte() | (readByte() << 8);
    }

    int readInt() {
      return readShort() | (readShort() << 16);
    }

    long readLong() {
      long low = readInt() & 0xffffffffL;
      long high = (long) readInt() << 32;
      return low | high;
    }

    float readFloat() {
      return Float.intBitsToFloat(readInt());
    }

    double readDouble() {
      return Double.longBitsToDouble(readLong());
    }

    byte[] readBytes() {
      int len = readInt();
      if (len < 0)
        throw new IllegalArgumentException("dynamic rpc: negative bytes length " + len);
      check(len);
      byte[] value = Arrays.copyOfRange(data, pos, pos + len);
      pos += len;
      return value;
    }

    String readString() {
      int len = readShort();
      if (len == 0)
        return null;
      if (len == 0xffff) {
        int end = pos;
        while (end < data.length && data[end] != 0)
          end++;
        if (end >= data.length)
          throw new IllegalArgumentException("dynamic rpc: unterminated long string");
        String value = decodeModifiedUtf8(data, pos, end - pos);
        pos = end + 1;
        return value;
      }
      check(len + 1);
      if (data[pos + len] != 0)
        throw new IllegalArgumentException("dynamic rpc: string missing NUL terminator");
      String value = decodeModifiedUtf8(data, pos, len);
      pos += len + 1;
      return value;
    }

    private void check(int len) {
      if (len < 0 || pos + len > data.length)
        throw new IllegalArgumentException("dynamic rpc: truncated response (need " + len
            + " bytes at " + pos + ", payload " + data.length + " bytes)");
    }
  }

  /** DataOutputStream.writeUTF 的编码（逐 UTF-16 code unit，NUL 为 C0 80）。 */
  private static byte[] modifiedUtf8(String value) {
    ByteArrayOutputStream out = new ByteArrayOutputStream(value.length() * 3);
    for (int i = 0; i < value.length(); i++) {
      int c = value.charAt(i);
      if (c >= 0x0001 && c <= 0x007f) {
        out.write(c);
      } else if (c <= 0x07ff) {
        out.write(0xc0 | (c >> 6));
        out.write(0x80 | (c & 0x3f));
      } else {
        out.write(0xe0 | (c >> 12));
        out.write(0x80 | ((c >> 6) & 0x3f));
        out.write(0x80 | (c & 0x3f));
      }
    }
    return out.toByteArray();
  }

  /**
   * 解 modified UTF-8（CESU-8）；遇到标准 UTF-8 的 4 字节序列（python 服务端
   * 的补充平面字符）整段回退 StandardCharsets.UTF_8。
   */
  private static String decodeModifiedUtf8(byte[] data, int offset, int length) {
    for (int i = offset; i < offset + length; i++) {
      if ((data[i] & 0xf8) == 0xf0)
        return new String(data, offset, length, StandardCharsets.UTF_8);
    }
    StringBuilder out = new StringBuilder(length);
    int i = offset;
    int end = offset + length;
    while (i < end) {
      int a = data[i++] & 0xff;
      if (a < 0x80) {
        out.append((char) a);
      } else if ((a & 0xe0) == 0xc0) {
        if (i >= end)
          return new String(data, offset, length, StandardCharsets.UTF_8);
        int b = data[i++] & 0x3f;
        out.append((char) (((a & 0x1f) << 6) | b));
      } else if ((a & 0xf0) == 0xe0) {
        if (i + 1 >= end)
          return new String(data, offset, length, StandardCharsets.UTF_8);
        int b = data[i++] & 0x3f;
        int c = data[i++] & 0x3f;
        out.append((char) (((a & 0x0f) << 12) | (b << 6) | c));
      } else {
        return new String(data, offset, length, StandardCharsets.UTF_8);
      }
    }
    return out.toString();
  }
}
