package io.github.ghiloufibg.ymir.network;

import java.nio.ByteBuffer;
import java.util.Optional;

/**
 * An unfragmented IPv4 packet (RFC 791).
 *
 * @param payload from its position to its limit
 */
record Ipv4Packet(int source, int destination, int protocol, ByteBuffer payload) {
  static final int ICMP = 1;
  static final int TCP = 6;
  static final int UDP = 17;
  static final int LARGEST_PAYLOAD = 1480;

  private static final int HEADER_SIZE = 20;
  private static final int VERSION_4 = 0x40;
  private static final int FRAGMENT_MASK = 0x3FFF;
  private static final int DO_NOT_FRAGMENT = 0x4000;
  private static final int TIME_TO_LIVE = 64;

  /** Empty for fragments, and for anything malformed. */
  static Optional<Ipv4Packet> parse(final ByteBuffer data) {
    if (data.remaining() < HEADER_SIZE) {
      return Optional.empty();
    }
    final int start = data.position();
    final int headerSize = (data.get(start) & 0xF) * 4;
    final int size = Short.toUnsignedInt(data.getShort(start + 2));
    if ((data.get(start) & 0xF0) != VERSION_4
        || headerSize < HEADER_SIZE
        || size < headerSize
        || size > data.remaining()
        || Checksum.of(data.slice(start, headerSize)) != 0
        || (data.getShort(start + 6) & FRAGMENT_MASK) != 0) {
      return Optional.empty();
    }
    return Optional.of(
        new Ipv4Packet(
            data.getInt(start + 12),
            data.getInt(start + 16),
            Byte.toUnsignedInt(data.get(start + 9)),
            data.slice(start + headerSize, size - headerSize)));
  }

  int size() {
    return HEADER_SIZE + payload.remaining();
  }

  void writeTo(final ByteBuffer target) {
    final int start = target.position();
    target
        .put((byte) (VERSION_4 | HEADER_SIZE / 4))
        .put((byte) 0)
        .putShort((short) size())
        .putShort((short) 0)
        .putShort((short) DO_NOT_FRAGMENT)
        .put((byte) TIME_TO_LIVE)
        .put((byte) protocol)
        .putShort((short) 0)
        .putInt(source)
        .putInt(destination);
    target.putShort(start + 10, (short) Checksum.of(target.slice(start, HEADER_SIZE)));
    target.put(payload.duplicate());
  }
}
