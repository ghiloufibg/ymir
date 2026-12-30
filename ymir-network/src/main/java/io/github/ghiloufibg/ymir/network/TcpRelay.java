package io.github.ghiloufibg.ymir.network;

import java.io.IOException;
import java.net.StandardSocketOptions;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.SocketChannel;
import java.nio.channels.UnresolvedAddressException;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;
import java.util.random.RandomGenerator;

/** All TCP connections of the guest. */
final class TcpRelay {
  private static final int MOST_CONNECTIONS = 1024;

  private record Endpoints(int guest, int guestPort, int address, int port) {}

  private final Selector selector;
  private final Consumer<Ipv4Packet> output;
  private final RandomGenerator random = RandomGenerator.getDefault();
  private final Map<Endpoints, TcpConnection> connections = new HashMap<>();

  TcpRelay(final Selector selector, final Consumer<Ipv4Packet> output) {
    this.selector = selector;
    this.output = output;
  }

  void receive(final Ipv4Packet packet) {
    TcpSegment.parse(packet)
        .ifPresent(
            segment -> {
              final Endpoints endpoints =
                  new Endpoints(
                      packet.source(),
                      segment.sourcePort(),
                      packet.destination(),
                      segment.destinationPort());
              final TcpConnection connection = connections.get(endpoints);
              if (connection != null && !connection.isClosed()) {
                connection.receive(segment);
              } else if (segment.has(TcpSegment.SYN) && !segment.has(TcpSegment.ACK)) {
                open(endpoints, segment);
              } else {
                refuse(endpoints, segment);
              }
            });
  }

  private void open(final Endpoints endpoints, final TcpSegment opening) {
    if (connections.size() >= MOST_CONNECTIONS || !Addresses.isReachable(endpoints.address())) {
      refuse(endpoints, opening);
      return;
    }
    SocketChannel channel = null;
    try {
      channel = SocketChannel.open();
      channel.configureBlocking(false);
      channel.setOption(StandardSocketOptions.TCP_NODELAY, true);
      channel.connect(Addresses.onHost(endpoints.address(), endpoints.port()));
      final SelectionKey key = channel.register(selector, SelectionKey.OP_CONNECT);
      final TcpConnection connection =
          new TcpConnection(
              channel, key, opening, random.nextInt(), segment -> send(endpoints, segment));
      key.attach((Runnable) connection::ready);
      connections.put(endpoints, connection);
    } catch (final IOException | UnresolvedAddressException e) {
      if (channel != null) {
        Channels.closeQuietly(channel);
      }
      refuse(endpoints, opening);
    }
  }

  /** Answers a segment that belongs to no connection (RFC 9293, section 3.5.2). */
  private void refuse(final Endpoints endpoints, final TcpSegment segment) {
    if (segment.has(TcpSegment.RST)) {
      return;
    }
    final boolean acknowledges = segment.has(TcpSegment.ACK);
    send(
        endpoints,
        new TcpSegment(
            segment.destinationPort(),
            segment.sourcePort(),
            acknowledges ? segment.acknowledgment() : 0,
            acknowledges ? 0 : segment.sequence() + segment.length(),
            acknowledges ? TcpSegment.RST : TcpSegment.RST | TcpSegment.ACK,
            0,
            0,
            ByteBuffer.allocate(0)));
  }

  private void send(final Endpoints endpoints, final TcpSegment segment) {
    output.accept(segment.toPacket(endpoints.address(), endpoints.guest()));
  }

  /** Nanoseconds until {@link #settle} has something to do. */
  long untilTimeout() {
    return connections.values().stream()
        .mapToLong(TcpConnection::untilTimeout)
        .min()
        .orElse(Long.MAX_VALUE);
  }

  /** Ends a round of work. */
  void settle() {
    for (final TcpConnection connection : connections.values()) {
      connection.checkTimer();
      connection.settle();
    }
    connections.values().removeIf(TcpConnection::isClosed);
  }

  void close() {
    connections.values().forEach(TcpConnection::close);
    connections.clear();
  }
}
