package qing.albatross.demo;

import android.os.Process;

import java.util.Arrays;

import qing.albatross.server.Broadcast;
import qing.albatross.server.DynamicRpcCodec;
import qing.albatross.server.RpcCallException;
import qing.albatross.server.UnixRpcClientInstance;
import qing.albatross.server.UnixRpcInstance;
import qing.albatross.server.UnixRpcServer;

/**
 * Java 侧 RPC 回归：同进程内起一个 UnixRpcServer，分别用「声明式客户端」和
 * 「动态客户端（不写接口声明）」调用。
 *
 * <p>覆盖：声明式 int/String/void + 广播；动态调用所有 Java RPC 支持的
 * 类型（int/long/float/double/boolean/byte/short/char/String/byte[] 与混合
 * 参数）、显式签名、void（只发包不等响应）、运行期注册 + refreshApis、错误
 * 路径（未知方法/参数个数/参数类型/签名不匹配/服务端异常）以及 codec 的
 * UTF-8/长串/JSON。
 *
 * <p>走 APK 广播链路（APK 测试链路 RpcTest）或宿主 JVM
 * （java 测试宿主 --class RpcTest）；两者都依赖 agent 的 RPC native 已
 * 初始化，未初始化时整类 SKIP（不是失败）。
 */
public final class RpcTest {

  public interface DeclaredApi {
    int add(int a, int b);

    String echo(String s);

    void touch(String s);

    @Broadcast
    String broadcast(String data);

    @Broadcast
    boolean ask(String question);
  }

  /**
   * 服务端完整 API。注意：UnixRpcMethodFactory 用 getDeclaredMethods()，接口继承
   * 的方法不会登记，所以这里平铺声明，不 extends DeclaredApi。
   */
  public interface ServerApi {
    int add(int a, int b);

    String echo(String s);

    void touch(String s);

    @Broadcast
    String broadcast(String data);

    @Broadcast
    boolean ask(String question);

    long addLong(long a, long b);

    float addFloat(float a, float b);

    double addDouble(double a, double b);

    boolean negate(boolean value);

    byte bumpByte(byte value);

    short bumpShort(short value);

    char nextChar(char value);

    byte[] reverseBytes(byte[] data);

    int mixed(String s, int i, boolean z, byte b, long l, short sh, float f, double d,
        char c, byte[] data);

    int fail(String message);
  }

  public interface ExtraApi {
    int extraValue();
  }

  public interface EmptyApi {
  }

  public static final class TestServer extends UnixRpcInstance implements ServerApi {
    static final String TOUCHED = "touched-by-client";
    volatile String touched;

    @Override
    public int add(int a, int b) {
      return a + b;
    }

    @Override
    public String echo(String s) {
      return "server:" + s;
    }

    @Override
    public void touch(String s) {
      touched = s;
    }

    @Override
    public native String broadcast(String data);

    @Override
    public native boolean ask(String question);

    @Override
    public long addLong(long a, long b) {
      return a + b;
    }

    @Override
    public float addFloat(float a, float b) {
      return a + b;
    }

    @Override
    public double addDouble(double a, double b) {
      return a + b;
    }

    @Override
    public boolean negate(boolean value) {
      return !value;
    }

    @Override
    public byte bumpByte(byte value) {
      return (byte) (value + 1);
    }

    @Override
    public short bumpShort(short value) {
      return (short) (value + 1);
    }

    @Override
    public char nextChar(char value) {
      return (char) (value + 1);
    }

    @Override
    public byte[] reverseBytes(byte[] data) {
      byte[] out = new byte[data.length];
      for (int i = 0; i < data.length; i++)
        out[i] = data[data.length - 1 - i];
      return out;
    }

    @Override
    public int mixed(String s, int i, boolean z, byte b, long l, short sh, float f, double d,
        char c, byte[] data) {
      return s.length() + i + (z ? 1 : 0) + b + (int) l + sh + (int) f + (int) d + c
          + data.length;
    }

    @Override
    public int fail(String message) {
      throw new IllegalStateException("boom:" + message);
    }

    @Override
    protected Class<?> getApi() {
      return ServerApi.class;
    }
  }

  public static final class DeclaredClient extends UnixRpcClientInstance implements DeclaredApi {
    @Override
    public native int add(int a, int b);

    @Override
    public native String echo(String s);

    @Override
    public native void touch(String s);

    @Override
    public String broadcast(String data) {
      return data + " from client";
    }

    @Override
    public boolean ask(String question) {
      return "yes".equals(question);
    }

    @Override
    protected Class<?> getApi() {
      return DeclaredApi.class;
    }
  }

  /** 不声明任何 RPC 方法：所有调用走 callDynamic。 */
  public static final class DynamicClient extends UnixRpcClientInstance implements EmptyApi {
    @Override
    protected Class<?> getApi() {
      return EmptyApi.class;
    }
  }

  public static final class ExtraImpl implements ExtraApi {
    @Override
    public int extraValue() {
      return 99;
    }
  }

  public static void test() {
    String socketPath = "albatross_rpc_test_" + Process.myPid() + "_" + System.nanoTime();
    TestServer server = new TestServer();
    UnixRpcServer rpcServer = server.createServer(socketPath, true);
    if (rpcServer == null) {
      throw TestRunner.skip("RPC native not initialized (UnixRpcServer.createServer returned null)");
    }
    try {
      TestRunner.run("declared", () -> testDeclared(socketPath, server, rpcServer));
      TestRunner.run("dynamic", () -> testDynamic(socketPath, server));
      TestRunner.run("dynamicErrors", () -> testDynamicErrors(socketPath));
      TestRunner.run("codec", RpcTest::testCodec);
    } finally {
      rpcServer.shutdown();
    }
  }

  private static void testDeclared(String socketPath, TestServer server, UnixRpcServer rpcServer)
      throws InterruptedException {
    DeclaredClient client = new DeclaredClient();
    assert client.createClient(socketPath, true) != null : "create declared client";
    try {
      assert client.add(20, 22) == 42 : "declared add";
      assert "server:hello".equals(client.echo("hello")) : "declared echo";
      client.touch(TestServer.TOUCHED);
      waitUntil(() -> TestServer.TOUCHED.equals(server.touched), "declared touch");
      waitUntil(() -> rpcServer.getSubscriberSize() > 0, "declared subscriber");
      String result = server.broadcast("hello");
      assert "hello from client".equals(result) : "declared broadcast=" + result;
      assert !server.ask("no") : "broadcast bool false";
      assert server.ask("yes") : "broadcast bool true";
    } finally {
      client.close();
      waitUntil(() -> rpcServer.getSubscriberSize() == 0, "declared subscriber close");
    }
  }

  private static void testDynamic(String socketPath, TestServer server) throws InterruptedException {
    DynamicClient client = new DynamicClient();
    assert client.createClient(socketPath, true) != null : "create dynamic client";
    try {
      assert "III".equals(client.getApiSignature("add")) : client.getApiSignature("add");
      assert "ss".equals(client.getApiSignature("echo")) : client.getApiSignature("echo");
      assert "IsIZBJSFDCb".equals(client.getApiSignature("mixed"))
          : client.getApiSignature("mixed");

      assert ((Integer) client.callDynamic("add", 20, 22)) == 42;
      assert "server:hello".equals(client.callDynamic("echo", "hello"));
      assert ((Long) client.callDynamic("add_long", 5L, 7L)) == 12L;
      assert ((Float) client.callDynamic("add_float", 1.5f, 2.5f)) == 4.0f;
      assert ((Double) client.callDynamic("add_double", 1.25, 2.75)) == 4.0;
      assert !((Boolean) client.callDynamic("negate", true)) : "negate true";
      assert ((Boolean) client.callDynamic("negate", false)) : "negate false";
      assert ((Byte) client.callDynamic("bump_byte", (byte) 6)) == (byte) 7;
      assert ((Short) client.callDynamic("bump_short", (short) -4)) == (short) -3;
      assert ((Character) client.callDynamic("next_char", 'A')) == 'B';
      byte[] reversed = (byte[]) client.callDynamic("reverse_bytes", new byte[]{1, 2, 3});
      assert Arrays.equals(reversed, new byte[]{3, 2, 1}) : Arrays.toString(reversed);
      int mixed = (Integer) client.callDynamic("mixed", "ab", 3, true, (byte) 4, 5L,
          (short) 6, 1.5f, 2.25, 'A', new byte[]{1, 2, 3});
      assert mixed == 92 : "mixed=" + mixed;
      assert ((Integer) client.callDynamicWithSignature("add", "III", 1, 2)) == 3;
      // void 动态调用：只发包不等响应（返回 null），服务端副作用要真的发生
      assert client.callDynamic("touch", "dynamic-touch") == null : "void returns null";
      waitUntil(() -> "dynamic-touch".equals(server.touched), "dynamic touch");

      // 运行期注册的新方法：刷新方法表前不可见，刷新后可按签名动态调用
      assert client.getApiSignature("extra_value") == null : "extra visible before register";
      server.registerApi(new ExtraImpl(), ExtraApi.class);
      assert client.refreshApis() > 0 : "refreshApis";
      assert "I".equals(client.getApiSignature("extra_value")) : client.getApiSignature("extra_value");
      assert ((Integer) client.callDynamic("extra_value")) == 99;
    } finally {
      client.close();
    }
  }

  private static void testDynamicErrors(String socketPath) {
    DynamicClient client = new DynamicClient();
    assert client.createClient(socketPath, true) != null : "create dynamic client (errors)";
    try {
      expectRpcCode("unknown method", -122, () -> client.callDynamic("no_such_method"));
      expectRpcCode("server exception", -121, () -> client.callDynamic("fail", "boom"));
      expectRpcCode("sign mismatch", -116,
          () -> client.callDynamicWithSignature("add", "IIJ", 1, 2L));
      expectThrows("arg count", IllegalArgumentException.class, () -> client.callDynamic("add", 1));
      expectThrows("arg type", IllegalArgumentException.class,
          () -> client.callDynamic("add", "x", 1));
      // void 方法也要按签名校验参数个数（发包前拒绝）
      expectThrows("void arg count", IllegalArgumentException.class,
          () -> client.callDynamic("touch"));
      // 错误之后连接仍可用
      assert ((Integer) client.callDynamic("add", 1, 2)) == 3 : "connection after errors";
    } finally {
      client.close();
    }
  }

  private static void testCodec() {
    assert ((Integer) DynamicRpcCodec.decode("x", "I", 0,
        DynamicRpcCodec.encode("x", "II", 42))) == 42;
    assert ((Short) DynamicRpcCodec.decode("x", "S", 0,
        DynamicRpcCodec.encode("x", "SS", (short) -3))) == (short) -3;
    assert ((Long) DynamicRpcCodec.decode("x", "J", 0,
        DynamicRpcCodec.encode("x", "JJ", 1L << 40))) == (1L << 40);
    assert ((Float) DynamicRpcCodec.decode("x", "F", 0,
        DynamicRpcCodec.encode("x", "FF", 1.5f))) == 1.5f;
    assert ((Double) DynamicRpcCodec.decode("x", "D", 0,
        DynamicRpcCodec.encode("x", "DD", 2.25))) == 2.25;
    assert ((Boolean) DynamicRpcCodec.decode("x", "Z", 1, null)) : "bool true";
    assert !((Boolean) DynamicRpcCodec.decode("x", "Z", 0, null)) : "bool false";
    assert ((Byte) DynamicRpcCodec.decode("x", "B", 7, null)) == (byte) 7;
    assert ((Character) DynamicRpcCodec.decode("x", "C", 'A', null)) == 'A';
    assert "hi".equals(DynamicRpcCodec.decode("x", "s", 0,
        DynamicRpcCodec.encode("x", "ss", "hi")));
    assert "{\"a\":1}".equals(DynamicRpcCodec.decode("x", "j", 0,
        DynamicRpcCodec.encode("x", "sj", "{\"a\":1}")));
    assert Arrays.equals((byte[]) DynamicRpcCodec.decode("x", "b", 0,
        DynamicRpcCodec.encode("x", "sb", new byte[]{1, 2, 3})), new byte[]{1, 2, 3});
    String unicode = "中文\u0000emoji:\uD83D\uDE00";
    assert unicode.equals(DynamicRpcCodec.decode("x", "s", 0,
        DynamicRpcCodec.encode("x", "ss", unicode))) : "modified utf-8 roundtrip";
    StringBuilder longString = new StringBuilder();
    for (int i = 0; i < 70000; i++)
      longString.append('a');
    assert longString.toString().equals(DynamicRpcCodec.decode("x", "s", 0,
        DynamicRpcCodec.encode("x", "ss", longString.toString()))) : "long string";
    // python 服务端标准 UTF-8 的 4 字节序列：退回标准解码
    byte[] standardEmoji = new byte[]{4, 0, (byte) 0xF0, (byte) 0x9F, (byte) 0x98,
        (byte) 0x80, 0};
    assert "\uD83D\uDE00".equals(DynamicRpcCodec.decode("x", "s", 0, standardEmoji));
    expectThrows("codec arg count", IllegalArgumentException.class,
        () -> DynamicRpcCodec.encode("x", "III", 1));
    expectThrows("codec arg type", IllegalArgumentException.class,
        () -> DynamicRpcCodec.encode("x", "II", "x"));
    assert DynamicRpcCodec.decode("x", "V", 0, null) == null;
  }

  private interface Call {
    Object run();
  }

  private interface Condition {
    boolean ok();
  }

  private static void waitUntil(Condition condition, String what) throws InterruptedException {
    long deadline = System.currentTimeMillis() + 2000;
    while (!condition.ok() && System.currentTimeMillis() < deadline)
      Thread.sleep(10);
    assert condition.ok() : "timeout waiting for " + what;
  }

  private static void expectRpcCode(String name, int expected, Call call) {
    try {
      Object value = call.run();
      throw new AssertionError(name + ": no exception, got " + value);
    } catch (RpcCallException e) {
      assert e.code == expected : name + ": code=" + e.code + " msg=" + e.getMessage();
    } catch (Throwable t) {
      throw new AssertionError(name + ": unexpected " + t, t);
    }
  }

  private static void expectThrows(String name, Class<? extends Throwable> type, Call call) {
    try {
      Object value = call.run();
      throw new AssertionError(name + ": no exception, got " + value);
    } catch (Throwable t) {
      if (type.isInstance(t))
        return;
      throw new AssertionError(name + ": expected " + type.getSimpleName() + ", got " + t, t);
    }
  }

  private RpcTest() {
  }
}
