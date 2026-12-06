package qing.albatross.demo;

import android.os.Process;

import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import qing.albatross.server.Broadcast;
import qing.albatross.server.UnixRpcClientInstance;
import qing.albatross.server.UnixRpcInstance;
import qing.albatross.server.UnixRpcServer;

/**
 * 声明式 RPC stub 在并发 GC 下不得卡住（GC 死锁回归）。
 *
 * <p>缺陷（已在 native 侧修复）：Java 方法的 quick code 入口被换成 broadcast_stub 后，
 * enter 监听器原先在**调用线程仍是 kRunnable** 的状态下直接做 socket 往返（阻塞
 * read）。ART 以为该线程在执行 compiled code、等它到 safepoint，于是并发 GC 的
 * SuspendAll 一直等它，而它要等"拿 mutator lock 才能回包的服务端线程"——三方互等到
 * SO_RCVTIMEO(60s) 才解开。。
 *
 * <p>修复把阻塞搬到真正的 JNI 调用里（派发层尾跳到 ART 的 generic JNI trampoline，
 * 线程在 kNative 状态做 socket 往返），GC 不再等它。
 *
 * <p>用例：声明式客户端循环调用（int/String 返回 + 服务端 @Broadcast 反向调用），
 * 同时起分配/显式 GC 线程制造 SuspendAll，并周期性 registerInstance 扩容服务端实例表。
 * 判据是**进展看门狗**：单次调用超过 {@link #STALL_LIMIT_MS} 没有新进展即判失败（修复
 * 前表现为卡满 60s，修复后整段压力窗口内调用持续完成）。走
 * JIT 宿主<serial> --class RpcGcStallTest；RPC native 未初始化时整类
 * SKIP。
 */
public final class RpcGcStallTest {

  /** 单次调用允许的最长"无进展"时间；修复前会卡满 SO_RCVTIMEO(60s)。 */
  private static final long STALL_LIMIT_MS = 10_000;
  /** 压力窗口：这段时间内调用线程必须持续有进展。 */
  private static final long PRESSURE_MS = 15_000;
  /** 服务端实例表扩容次数上限（每次都会让 instanceList 增长，制造分发侧并发）。 */
  private static final int REGISTER_ROUNDS = 200;

  public interface StallApi {
    int add(int a, int b);

    String echo(String s);

    @Broadcast
    String chime(String data);
  }

  public static final class StallServer extends UnixRpcInstance implements StallApi {
    @Override
    public int add(int a, int b) {
      return a + b;
    }

    @Override
    public String echo(String s) {
      return "server:" + s;
    }

    /** 广播 stub（native 占位，registerBroadcast 会替换入口点）。 */
    @Override
    public native String chime(String data);

    @Override
    protected Class<?> getApi() {
      return StallApi.class;
    }
  }

  public static final class StallClient extends UnixRpcClientInstance implements StallApi {
    @Override
    public native int add(int a, int b);

    @Override
    public native String echo(String s);

    @Override
    public String chime(String data) {
      return "client:" + data;
    }

    @Override
    protected Class<?> getApi() {
      return StallApi.class;
    }
  }

  /** 只给"并发注册"压力用的独立 API：不动客户端已经绑定的 cmd 映射。 */
  public interface ExtraApi {
    int extra();
  }

  public static final class ExtraImpl implements ExtraApi {
    @Override
    public int extra() {
      return 1;
    }
  }

  public static void test() {
    String socketPath = "albatross_rpc_gc_stall_" + Process.myPid() + "_" + System.nanoTime();
    StallServer server = new StallServer();
    UnixRpcServer rpcServer = server.createServer(socketPath, true);
    if (rpcServer == null) {
      throw TestRunner.skip("RPC native not initialized (UnixRpcServer.createServer returned null)");
    }
    StallClient client = new StallClient();
    if (client.createClient(socketPath, true) == null) {
      shutdownServer(rpcServer);
      throw TestRunner.skip("RPC native not initialized (UnixRpcClientInstance.createClient returned null)");
    }
    try {
      TestRunner.run("declarativeCallsUnderGcPressure",
          () -> callsUnderGcPressure(server, client, rpcServer));
    } finally {
      client.close();
      shutdownServer(rpcServer);
    }
  }

  private static void callsUnderGcPressure(StallServer server, StallClient client,
      UnixRpcServer rpcServer) throws Exception {
    // 先确定链路是通的（native 未初始化/服务端方法缺失会在这里立刻炸，而不是被
    // 后面的压力掩盖成"超时"）。
    assert client.add(20, 22) == 42 : "warmup add";
    assert "server:warmup".equals(client.echo("warmup")) : "warmup echo";
    waitSubscriber(rpcServer, 1);
    // 服务端 @Broadcast 方法同样走阻塞往返（registerBroadcast 换掉了它的入口点）。
    String chime = server.chime("ping");
    assert "client:ping".equals(chime) : "warmup broadcast=" + chime;

    AtomicBoolean stop = new AtomicBoolean();
    AtomicBoolean stalled = new AtomicBoolean();
    AtomicLong lastProgress = new AtomicLong(System.currentTimeMillis());
    AtomicLong calls = new AtomicLong();
    AtomicReference<Throwable> workerFailure = new AtomicReference<>();
    CountDownLatch workerDone = new CountDownLatch(1);

    // 调用线程：声明式 stub（native 方法入口被替换）连续往返；每次成功算一次进展。
    Thread caller = new Thread(() -> {
      try {
        int round = 0;
        while (!stop.get() && !stalled.get()) {
          int a = round & 0x3ff;
          int sum = client.add(a, 7);
          if (sum != a + 7)
            throw new AssertionError("declarative add mismatch: " + a + "+7 != " + sum);
          String echoed = client.echo("r" + a);
          if (!("server:r" + a).equals(echoed))
            throw new AssertionError("declarative echo mismatch: " + echoed);
          calls.addAndGet(2);
          lastProgress.set(System.currentTimeMillis());
          round++;
        }
      } catch (Throwable t) {
        workerFailure.set(t);
      } finally {
        workerDone.countDown();
      }
    }, "rpc-gc-stall-caller");
    caller.setDaemon(true);

    // 分配线程：制造 young-gen churn，让 ConcurrentCopying 频繁 flip（SuspendAll）。
    Thread garbage = new Thread(() -> {
      long sink = 0;
      try {
        while (!stop.get() && !stalled.get()) {
          byte[] block = new byte[8 * 1024];
          block[0] = (byte) sink;
          sink += block[0];
          garbageSink = sink;
        }
      } catch (Throwable ignored) {
      }
    }, "rpc-gc-stall-garbage");
    garbage.setDaemon(true);

    // 显式 GC 线程：System.gc() 走 STW 压缩式收集，SuspendAll 必须能挂起调用线程。
    Thread explicitGc = new Thread(() -> {
      try {
        while (!stop.get() && !stalled.get()) {
          System.gc();
          Thread.sleep(20);
        }
      } catch (Throwable ignored) {
      }
    }, "rpc-gc-stall-explicit-gc");
    explicitGc.setDaemon(true);

    // 服务端实例表扩容：分发路径与注册并发的现场（原缺陷复现里的另一个成分）。
    Thread registrar = new Thread(() -> {
      try {
        for (int i = 0; i < REGISTER_ROUNDS && !stop.get() && !stalled.get(); i++) {
          rpcServer.registerApi(new ExtraImpl(), ExtraApi.class);
          Thread.sleep(5);
        }
      } catch (Throwable t) {
        // 注册失败是另一类问题：只在调用线程之外记录，避免掩盖超时判据
        workerFailure.compareAndSet(null, t);
      }
    }, "rpc-gc-stall-registrar");
    registrar.setDaemon(true);

    caller.start();
    garbage.start();
    explicitGc.start();
    registrar.start();

    Throwable stallFailure = null;
    long deadline = System.currentTimeMillis() + PRESSURE_MS;
    while (System.currentTimeMillis() < deadline) {
      Thread.sleep(100);
      if (workerFailure.get() != null)
        break;
      long idle = System.currentTimeMillis() - lastProgress.get();
      if (idle > STALL_LIMIT_MS) {
        stalled.set(true);
        stallFailure = new AssertionError("declarative RPC call made no progress for " + idle
            + "ms (> " + STALL_LIMIT_MS + "ms): GC suspend-all is waiting for the calling thread;"
            + " calls=" + calls.get());
        break;
      }
    }
    stop.set(true);

    // 卡住时调用线程还在 socket 上，不能 join 它；先把现场（全部线程栈）打到日志里。
    if (stallFailure != null)
      dumpThreads(stallFailure, calls.get());
    Throwable failure = stallFailure != null ? stallFailure : workerFailure.get();
    if (failure != null) {
      // 失败分支不清理 client/server：调用线程可能仍握在阻塞调用里，关闭只会制造
      // 二次噪音（进程随后退出，daemon 线程随之结束）。
      if (failure instanceof RuntimeException)
        throw (RuntimeException) failure;
      if (failure instanceof Error)
        throw (Error) failure;
      throw new RuntimeException(failure);
    }
    // 正常收尾：等调用线程自己退出（它每轮都有进展，最多一个往返的时间）。
    if (!workerDone.await(30, TimeUnit.SECONDS))
      throw new AssertionError("caller thread did not finish after pressure window");
    if (calls.get() < 100)
      throw new AssertionError("too few declarative calls in the pressure window: " + calls.get());
  }

  /** 先停服务端循环再 join（join 抛 InterruptedException，测试入口不声明 throws）。 */
  private static void shutdownServer(UnixRpcServer rpcServer) {
    rpcServer.shutdown();
    try {
      rpcServer.join(5000);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  /** 分配线程的"消费点"，避免分配被优化掉（字段写入不会被消除）。 */
  private static volatile long garbageSink;

  private static void waitSubscriber(UnixRpcServer server, int want) throws InterruptedException {
    long deadline = System.currentTimeMillis() + 3000;
    while (server.getSubscriberSize() < want && System.currentTimeMillis() < deadline)
      Thread.sleep(5);
    assert server.getSubscriberSize() >= want : "no subscriber on server";
  }

  private static void dumpThreads(Throwable cause, long calls) {
    System.out.println("[gc-stall] FAILED calls=" + calls + " cause=" + cause);
    Map<Thread, StackTraceElement[]> stacks = Thread.getAllStackTraces();
    for (Map.Entry<Thread, StackTraceElement[]> entry : stacks.entrySet()) {
      Thread thread = entry.getKey();
      System.out.println("[gc-stall] \"" + thread.getName() + "\" state=" + thread.getState());
      for (StackTraceElement element : entry.getValue())
        System.out.println("[gc-stall]     at " + element);
    }
  }

  private RpcGcStallTest() {
  }
}
