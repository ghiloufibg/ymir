package io.github.ghiloufibg.ymir.network;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.DatagramChannel;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.UnresolvedAddressException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Sends the guest's datagrams from sockets of the host, one for each pair of endpoints, and returns
 * the answers. Sockets close when they have not been used for a while.
 */
final class UdpRelay {
  private static final long IDLE_NANOS = 60_000_000_000L;
  private static final int MOST_FLOWS = 256;

  private record Endpoints(int guest, int guestPort, int address, int port) {}

  private static final class Flow {
    private final DatagramChannel channel;
    private long lastUse = System.nanoTime();

    private Flow(final DatagramChannel channel) {
      this.channel = channel;
    }
  }

  private final Selector selector;
  private final Consumer<Ipv4Packet> output;
  private final ByteBuffer buffer = ByteBuffer.allocate(0xFFFF);

  /** The least recently used first. */
  private final Map<Endpoints, Flow> flows = new LinkedHashMap<>(16, 0.75f, true);

  UdpRelay(final Selector selector, final Consumer<Ipv4Packet> output) {
    this.selector = selector;
    this.output = output;
  }

  void receive(final Ipv4Packet packet, final UdpDatagram datagram) {
    if (!Addresses.isReachable(packet.destination()) || datagram.destinationPort() == 0) {
      return;
    }
    final Endpoints endpoints =
        new Endpoints(
            packet.source(),
            datagram.sourcePort(),
            packet.destination(),
            datagram.destinationPort());
    try {
      final Flow known = flows.get(endpoints);
      final Flow flow = known == null ? open(endpoints) : known;
      flow.lastUse = System.nanoTime();
      flow.channel.write(datagram.data());
    } catch (final IOException | UnresolvedAddressException e) {
      close(endpoints); // Datagrams may get lost.
    }
  }

  private Flow open(final Endpoints endpoints) throws IOException {
    if (flows.size() >= MOST_FLOWS) {
      close(flows.keySet().iterator().next());
    }
    final Flow flow = new Flow(DatagramChannel.open());
    flows.put(endpoints, flow);
    flow.channel.configureBlocking(false);
    flow.channel.connect(Addresses.onHost(endpoints.address(), endpoints.port()));
    flow.channel.register(
        selector, SelectionKey.OP_READ, (Runnable) () -> returnAnswers(endpoints, flow));
    return flow;
  }

  private void returnAnswers(final Endpoints endpoints, final Flow flow) {
    try {
      // Unlike read(), this distinguishes an empty datagram from none.
      while (flow.channel.receive(buffer.clear()) != null) {
        flow.lastUse = System.nanoTime();
        if (buffer.position() <= UdpDatagram.LARGEST_DATA) {
          output.accept(
              new UdpDatagram(endpoints.port(), endpoints.guestPort(), buffer.flip())
                  .toPacket(endpoints.address(), endpoints.guest()));
        }
      }
    } catch (final IOException e) {
      close(endpoints); // Nobody listens there.
    }
  }

  private void close(final Endpoints endpoints) {
    final Flow flow = flows.remove(endpoints);
    if (flow != null) {
      Channels.closeQuietly(flow.channel);
    }
  }

  /** Nanoseconds until {@link #settle} has something to do. */
  long untilTimeout() {
    if (flows.isEmpty()) {
      return Long.MAX_VALUE;
    }
    final Flow oldest = flows.values().iterator().next();
    return Math.max(0, oldest.lastUse + IDLE_NANOS - System.nanoTime());
  }

  /** Closes idle sockets. */
  void settle() {
    flows
        .values()
        .removeIf(
            flow -> {
              final boolean idle = System.nanoTime() - flow.lastUse >= IDLE_NANOS;
              if (idle) {
                Channels.closeQuietly(flow.channel);
              }
              return idle;
            });
  }

  void close() {
    flows.values().forEach(flow -> Channels.closeQuietly(flow.channel));
    flows.clear();
  }
}
