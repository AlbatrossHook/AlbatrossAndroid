package qing.albatross.demo;

import android.os.Process;

import java.lang.reflect.Field;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import qing.albatross.server.Broadcast;
import qing.albatross.server.UnixRpcClient;
import qing.albatross.server.UnixRpcClientInstance;
import qing.albatross.server.UnixRpcInstance;
import qing.albatross.server.UnixRpcServer;

/**
 * JavaRpcExtra 生命周期回归（2026-10-31 审核 P2-3）。
 *
 * <p>缺陷：{@code destroyUnixClient} 在 Java 线程里先摘 epoll 注册、再 {@code delete}
 * JavaRpcExtra（连带客户端对象）。共享 {@code EpollManager} 线程可能已经抓取了该 fd 的
 * handler、正停在 {@code client_msg_handler → onDisconnectCallback} 里（Java 回调可任意
 * 阻塞）——destroy 返回后 epoll 线程继续使用已释放的 client/userData/instance_lock，是
 * UAF。旧实现里 {@code instance_lock} 加在已释放对象上，救不了。
 *
 * <p>修复把 extra 的生命周期改成引用计数（owner 引用 + epoll 注册引用 + 在飞回调引用），
 * 最后一个引用析构并连带 delete ownedClient（native 侧，见 src/android/rpc_server.cpp）。
 * 分发路径的 instanceList 读取另外改成锁内取局部引用（并发 registerInstance 扩容时的
 * 读写安全），但那需要"注册与在途分发并发"才能覆盖，单测会引入既有的 GC/线程状态时序
 * ，不在本用例里做。
 *
 * <p>用例把 epoll 线程钉死在 Java 回调里（CountDownLatch），再由另一线程完成 destroy，
 * 从而稳定复现"回调还在执行、对象已经被 destroy"的窗口——不依赖概率窗口：
 * <ul>
 *   <li>{@code broadcastInFlightWhenClientDestroyed}：client 的广播回调阻塞时 destroy
 *       客户端。修复后 handler 返回时连接已关闭（send 失败 → EPOLL_QUIT），必须仍在
 *       存活对象上走完 onDisconnectCallback，Java onClose 恰好收到 1 次；修复前
 *       client/userData 已被 free（userData 被置 null），onClose 丢失（0 次）或
 *       直接崩在已释放内存上。</li>
 *   <li>{@code disconnectCallbackInFlightWhenClientDestroyed}：服务端 shutdown 关闭
 *       订阅连接时 client 的 onClose 阻塞，期间 destroy 客户端；修复前后都应恰好 1 次、
 *       进程存活（修复前 UAF 落在回调返回之后，是最容易在真机上碰到的时序）。</li>
 * </ul>
 *
 * <p>走 JIT 宿主<serial> --class RpcInstanceLifecycleStressTest（宿主
 * JVM，native 侧就是被测的新 .so）或 APK 广播链路；RPC native 未初始化时整类 SKIP。
 */
public final class RpcInstanceLifecycleStressTest {

  /** 每轮都重建 server/client：用例的目标就是 destroy 与回调的时序，而不是长连接吞吐。 */
  private static final int LIFECYCLE_ROUNDS = 40;
  /** epoll 线程被钉在 Java 回调里时，等对端完成 destroy 的上限。 */
  private static final long LATCH_TIMEOUT_MS = 10_000;

  public interface LifecycleApi {
    int add(int a, int b);

    @Broadcast
    String chime(String data);
  }

  public static final class LifecycleServer extends UnixRpcInstance implements LifecycleApi {
    @Override
    public int add(int a, int b) {
      return a + b;
    }

    /** broadcast stub（native 占位，registerBroadcast 会替换入口点）。 */
    @Override
    public native String chime(String data);

    @Override
    protected Class<?> getApi() {
      return LifecycleApi.class;
    }
  }

  /**
   * 客户端：chime（广播回调，跑在共享 epoll 线程）与 onClose（断开回调，同样跑在 epoll
   * 线程）都可以被 latch 阻塞，让 destroy 与"回调正在执行"重叠。
   */
  public static final class LifecycleClient extends UnixRpcClientInstance implements LifecycleApi {
    final CountDownLatch broadcastEntered = new CountDownLatch(1);
    final CountDownLatch broadcastRelease = new CountDownLatch(1);
    final CountDownLatch broadcastReturned = new CountDownLatch(1);
    final CountDownLatch closeEntered = new CountDownLatch(1);
    final CountDownLatch closeRelease = new CountDownLatch(1);
    final CountDownLatch closeReturned = new CountDownLatch(1);
    final AtomicInteger broadcastCount = new AtomicInteger();
    final AtomicInteger closeCount = new AtomicInteger();
    /* 每个实例只发一次 close()：UnixRpcClientInstance.close() 与 UnixRpcClient.run() 的
     * "messages = null" 有 TOCTOU（nested java 仓既有问题），重复 close 会 NPE。 */
    final AtomicBoolean stopRequested = new AtomicBoolean();
    volatile boolean blockBroadcast;
    volatile boolean blockClose;

    @Override
    public native int add(int a, int b);

    @Override
    public String chime(String data) {
      broadcastCount.incrementAndGet();
      broadcastEntered.countDown();
      if (blockBroadcast)
        await(broadcastRelease);
      broadcastReturned.countDown();
      return "pong:" + data;
    }

    @Override
    public void onClose() {
      closeCount.incrementAndGet();
      closeEntered.countDown();
      if (blockClose)
        await(closeRelease);
      /* 不调 super.onClose()：默认实现 close() 与 UnixRpcClient.run() 的
       * "messages = null" 存在 TOCTOU（close 读到非空、put 时已被置空 → NPE），
       * 属于 nested java 仓的既有问题；本用例只管 native 生命周期，自己 close()+join，
       * 保证每个客户端只被本线程关一次。 */
      closeReturned.countDown();
    }

    @Override
    protected Class<?> getApi() {
      return LifecycleApi.class;
    }
  }

  /** UnixRpcClient.subscriberObj：Java 侧订阅连接 destroy 完成的判据（join 后必为 0）。 */
  private static final Field CLIENT_FIELD;
  private static final Field SUBSCRIBER_OBJ_FIELD;

  static {
    try {
      CLIENT_FIELD = UnixRpcClientInstance.class.getDeclaredField("client");
      CLIENT_FIELD.setAccessible(true);
      SUBSCRIBER_OBJ_FIELD = UnixRpcClient.class.getDeclaredField("subscriberObj");
      SUBSCRIBER_OBJ_FIELD.setAccessible(true);
    } catch (Exception e) {
      throw new ExceptionInInitializerError(e);
    }
  }

  public static void test() {
    TestRunner.run("broadcastInFlightWhenClientDestroyed", () -> runCase(true));
    TestRunner.run("disconnectCallbackInFlightWhenClientDestroyed", () -> runCase(false));
  }

  private static void runCase(boolean broadcastInFlight) throws Exception {
    try {
      lifecycleCase(broadcastInFlight);
    } catch (Throwable t) {
      System.out.println("[lifecycle] FAILED thread=" + Thread.currentThread().getName()
          + " broadcastInFlight=" + broadcastInFlight);
      t.printStackTrace(System.out);
      throw t;
    }
  }

  private static String uniqueSocket() {
    return "albatross_rpc_lifecycle_" + Process.myPid() + "_" + System.nanoTime();
  }

  /**
   * @param broadcastInFlight true=先让客户端广播回调阻塞再 destroy（handler 返回后连接已
   *                          关闭，必须走 onDisconnectCallback）；false=服务端 shutdown
   *                          关闭订阅连接、onClose 阻塞时 destroy
   */
  private static void lifecycleCase(boolean broadcastInFlight) throws Exception {
    for (int round = 0; round < LIFECYCLE_ROUNDS; round++) {
      String socket = uniqueSocket();
      LifecycleServer server = new LifecycleServer();
      UnixRpcServer rpcServer = server.createServer(socket, true);
      if (rpcServer == null)
        throw TestRunner.skip("RPC native not initialized (createServer returned null)");
      LifecycleClient client = new LifecycleClient();
      if (client.createClient(socket, true) == null) {
        rpcServer.shutdown();
        rpcServer.join(5000);
        throw TestRunner.skip("RPC native not initialized (createClient returned null)");
      }
      try {
        check(((Integer) client.add(20, 22)) == 42, "add before race");
        waitSubscriber(rpcServer, 1);
        if (broadcastInFlight) {
          client.blockBroadcast = true;
          final int currentRound = round;
          Thread broadcaster = new Thread(() -> server.chime("round-" + currentRound), "rpc-broadcast");
          broadcaster.start();
          await(client.broadcastEntered, "client broadcast callback entered");
          // epoll 线程现在钉在 client.chime() 里：destroy 完成时它还在 handler 内。
          destroyClient(client);
          client.blockBroadcast = false;
          client.broadcastRelease.countDown();
          check(client.broadcastReturned.await(LATCH_TIMEOUT_MS, TimeUnit.MILLISECONDS),
              "broadcast callback did not return");
          /* 修复后：销毁连接使响应 send 失败 → handler 返回 EPOLL_QUIT → epoll 线程
           * 仍在存活对象上调用 onDisconnectCallback → Java onClose 恰好 1 次。
           * 修复前：client/extra 已 free（userData 被置 null），回调丢失（0 次）或崩。 */
          check(client.closeReturned.await(LATCH_TIMEOUT_MS, TimeUnit.MILLISECONDS),
              "onClose was not delivered after destroy raced the in-flight broadcast"
                  + " (closeCount=" + client.closeCount.get() + ")");
          check(client.closeCount.get() == 1,
              "onClose ran " + client.closeCount.get() + " times");
          check(client.broadcastCount.get() == 1,
              "broadcast handler ran " + client.broadcastCount.get() + " times");
          broadcaster.join(5000);
          check(!broadcaster.isAlive(), "broadcaster thread did not finish");
          // 同一 server 仍可用（服务端 run 线程 + 共享 epoll 线程都没被拖坏）。
          verifyClientOnServer(socket, round);
        } else {
          client.blockClose = true;
          rpcServer.shutdown();
          await(client.closeEntered, "client onClose entered");
          // epoll 线程钉在 onClose 里：destroy 完成时回调仍在执行。
          destroyClient(client);
          client.blockClose = false;
          client.closeRelease.countDown();
          check(client.closeReturned.await(LATCH_TIMEOUT_MS, TimeUnit.MILLISECONDS),
              "onClose callback did not return");
          check(client.closeCount.get() == 1,
              "onClose ran " + client.closeCount.get() + " times");
          // server 已 shutdown：用新的 server+client 验证 epoll 管理器仍能建/断连接。
          verifyFreshPair(round);
        }
      } finally {
        client.blockBroadcast = false;
        client.blockClose = false;
        client.broadcastRelease.countDown();
        client.closeRelease.countDown();
        destroyClient(client);
        rpcServer.shutdown();
        rpcServer.join(5000);
      }
    }
  }

  private static void verifyClientOnServer(String socket, int round) throws Exception {
    LifecycleClient fresh = new LifecycleClient();
    if (fresh.createClient(socket, true) == null)
      throw new AssertionError("fresh client create failed at round " + round);
    try {
      check(((Integer) fresh.add(1, round)) == 1 + round,
          "fresh client add after race (round " + round + ")");
    } finally {
      destroyClient(fresh);
    }
  }

  private static void verifyFreshPair(int round) throws Exception {
    String socket = uniqueSocket();
    LifecycleServer server = new LifecycleServer();
    UnixRpcServer rpcServer = server.createServer(socket, true);
    if (rpcServer == null)
      throw new AssertionError("fresh server create failed at round " + round);
    LifecycleClient fresh = new LifecycleClient();
    if (fresh.createClient(socket, true) == null) {
      rpcServer.shutdown();
      rpcServer.join(5000);
      throw new AssertionError("fresh client create failed (new pair) at round " + round);
    }
    try {
      check(((Integer) fresh.add(2, round)) == 2 + round,
          "fresh pair add after race (round " + round + ")");
    } finally {
      destroyClient(fresh);
      rpcServer.shutdown();
      rpcServer.join(5000);
    }
  }

  /** close() 只是投递停止消息，join 客户端线程才能确认两处 destroyUnixClient 已完成。 */
  private static void destroyClient(LifecycleClient instance) throws Exception {
    /* 只发一次 close()：第二次 close 与 run() 的 messages=null 竞争会 NPE
     * （nested java 仓既有 TOCTOU）。 */
    if (instance.stopRequested.compareAndSet(false, true)) {
      try {
        instance.close();
      } catch (NullPointerException e) {
        /* UnixRpcClientInstance.close() 与 UnixRpcClient.run() 的 messages=null 存在
         * TOCTOU（nested java 仓既有问题）：客户端线程已经自己走完 shutdown 时，
         * close() 会在 request() 里对已置空的队列 put 而 NPE。已处于"已停止"目标态，
         * 交给下面的 join + subscriberObj 断言确认 destroy 完成。 */
      }
    }
    joinClientThread(instance);
  }

  private static void joinClientThread(UnixRpcClientInstance instance) throws Exception {
    UnixRpcClient client = (UnixRpcClient) CLIENT_FIELD.get(instance);
    check(client != null, "client thread");
    client.join(LATCH_TIMEOUT_MS);
    check(!client.isAlive(), "client thread did not finish");
    /* join 之后订阅连接的 destroyUnixClient 必然已完成（run() 先 destroy 再退出）。 */
    check(SUBSCRIBER_OBJ_FIELD.getLong(client) == 0, "subscriberObj not cleared");
  }

  private static void waitSubscriber(UnixRpcServer server, int want) throws InterruptedException {
    long deadline = System.currentTimeMillis() + 3000;
    while (server.getSubscriberSize() < want && System.currentTimeMillis() < deadline)
      Thread.sleep(5);
    check(server.getSubscriberSize() >= want, "no subscriber on server");
  }

  private static void await(CountDownLatch latch, String what) {
    try {
      if (!latch.await(LATCH_TIMEOUT_MS, TimeUnit.MILLISECONDS))
        throw new AssertionError("timeout waiting for " + what);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new AssertionError("interrupted waiting for " + what, e);
    }
  }

  private static void await(CountDownLatch latch) {
    await(latch, "latch");
  }

  private static void check(boolean condition, String message) {
    if (!condition)
      throw new AssertionError(message);
  }

  private RpcInstanceLifecycleStressTest() {
  }
}
