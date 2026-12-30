package io.github.ghiloufibg.ymir.network;

import java.net.InetAddress;
import java.nio.ByteBuffer;
import java.util.Optional;
import java.util.function.Function;

/** Speaks the raw protocols, so that a test decides about every packet. */
final class TestGuest implements AutoCloseable {
  static final byte[] MAC = {0x52, 0x54, 0x00, 0x12, 0x34, 0x56};
  private static final int HEADER_SIZE = 14;
  private static final long PATIENCE_NANOS = 10_000_000_000L;

  private final UserNetwork network =
      UserNetwork.start(name -> new InetAddress[] {InetAddress.getByName("192.0.2.7")});

  UserNetwork network() {
    return network;
  }

  void send(final int type, final ByteBuffer content) {
    network.send(
        ByteBuffer.allocate(HEADER_SIZE + content.remaining())
            .put(new byte[6])
            .put(MAC)
            .putShort((short) type)
            .put(content)
            .array());
  }

  void send(final Ipv4Packet packet) {
    final ByteBuffer content = ByteBuffer.allocate(packet.size());
    packet.writeTo(content);
    send(0x0800, content.flip());
  }

  /** Waits for a frame. */
  ByteBuffer receive() {
    final long deadline = System.nanoTime() + PATIENCE_NANOS;
    while (System.nanoTime() < deadline) {
      final byte[] frame = network.receive();
      if (frame != null) {
        return ByteBuffer.wrap(frame);
      }
      pause(1);
    }
    throw new AssertionError("Nothing arrived");
  }

  /** Waits for an IP packet, which must be the next frame. */
  <T> T receive(final Function<Ipv4Packet, Optional<T>> parser) {
    final ByteBuffer frame = receive();
    return Ipv4Packet.parse(frame.slice(HEADER_SIZE, frame.remaining() - HEADER_SIZE))
        .flatMap(parser)
        .orElseThrow(() -> new AssertionError("An unexpected frame arrived"));
  }

  /** Whether nothing arrives for a while. */
  boolean isSilentFor(final int milliseconds) {
    pause(milliseconds);
    return network.receive() == null;
  }

  static void pause(final int milliseconds) {
    try {
      Thread.sleep(milliseconds);
    } catch (final InterruptedException e) {
      throw new AssertionError(e);
    }
  }

  static byte[] bytes(final ByteBuffer data) {
    final byte[] bytes = new byte[data.remaining()];
    data.duplicate().get(bytes);
    return bytes;
  }

  @Override
  public void close() {
    network.close();
  }
}
