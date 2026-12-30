package io.github.ghiloufibg.ymir.network;

import io.github.ghiloufibg.ymir.core.YmirDeviceException;
import io.github.ghiloufibg.ymir.core.YmirLog;
import io.github.ghiloufibg.ymir.devices.NetworkLink;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.util.Queue;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Connects a guest to the host's network without any privileges. All the work happens on one
 * thread, except for resolving names, which can block. It meets the emulation thread only in two
 * queues of frames. When one of them is full, frames get lost, as on any network.
 */
public final class UserNetwork implements NetworkLink {
  private static final System.Logger LOG = YmirLog.of(UserNetwork.class);
  private static final int QUEUED_FRAMES = 1024;
  private static final int QUEUED_NAMES = 64;
  private static final int NAME_THREADS = 4;
  private static final long NANOS_PER_MILLISECOND = 1_000_000L;

  private final Queue<byte[]> fromGuest = new ArrayBlockingQueue<>(QUEUED_FRAMES);
  private final Queue<byte[]> toGuest = new ArrayBlockingQueue<>(QUEUED_FRAMES);
  private final Queue<Runnable> tasks = new ConcurrentLinkedQueue<>();
  private final Selector selector;
  private final Gateway gateway;
  private final NameServer nameServer;
  private final ThreadPoolExecutor nameThreads;
  private final Thread thread;
  private volatile Runnable arrival = () -> {};
  private volatile boolean closed;

  private UserNetwork(final Selector selector, final NameServer.Resolver resolver) {
    this.selector = selector;
    this.gateway = new Gateway(selector, this::deliver, this::resolve);
    this.nameServer = new NameServer(resolver);
    this.nameThreads =
        new ThreadPoolExecutor(
            NAME_THREADS,
            NAME_THREADS,
            0,
            TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(QUEUED_NAMES),
            Thread.ofPlatform().daemon().name("ymir-names-", 0).factory(),
            new ThreadPoolExecutor.DiscardPolicy()); // The guest will ask again.
    this.thread = Thread.ofPlatform().daemon().name("ymir-network").unstarted(this::run);
  }

  public static UserNetwork start() {
    return start(InetAddress::getAllByName);
  }

  static UserNetwork start(final NameServer.Resolver resolver) {
    try {
      final UserNetwork network = new UserNetwork(Selector.open(), resolver);
      network.thread.start();
      return network;
    } catch (final IOException e) {
      throw new YmirDeviceException("Cannot use the host's network", e);
    }
  }

  @Override
  public void send(final byte[] frame) {
    fromGuest.offer(frame);
    selector.wakeup();
  }

  @Override
  public byte[] receive() {
    return toGuest.poll();
  }

  @Override
  public void onArrival(final Runnable action) {
    arrival = action;
  }

  private void deliver(final byte[] frame) {
    toGuest.offer(frame);
    arrival.run();
  }

  private void resolve(final ByteBuffer query, final Consumer<ByteBuffer> response) {
    nameThreads.execute(
        () ->
            nameServer
                .answer(query)
                .ifPresent(
                    answer -> {
                      tasks.add(() -> response.accept(answer));
                      selector.wakeup();
                    }));
  }

  private void run() {
    try {
      while (!closed) {
        select();
        for (byte[] frame = fromGuest.poll(); frame != null; frame = fromGuest.poll()) {
          gateway.receive(frame);
        }
        for (Runnable task = tasks.poll(); task != null; task = tasks.poll()) {
          task.run();
        }
        gateway.settle();
      }
    } catch (final IOException e) {
      LOG.log(System.Logger.Level.ERROR, "The network has failed", e);
    } finally {
      gateway.close();
    }
  }

  private void select() throws IOException {
    final long nanos = gateway.untilTimeout();
    if (nanos == Long.MAX_VALUE) {
      selector.select(UserNetwork::ready);
    } else {
      selector.select(UserNetwork::ready, nanos / NANOS_PER_MILLISECOND + 1);
    }
  }

  private static void ready(final SelectionKey key) {
    ((Runnable) key.attachment()).run();
  }

  /** Breaks all connections. */
  @Override
  public void close() {
    closed = true;
    selector.wakeup();
    nameThreads.shutdownNow();
    try {
      thread.join();
      selector.close();
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
    } catch (final IOException e) {
      LOG.log(System.Logger.Level.WARNING, "Cannot close the network", e);
    }
  }
}
