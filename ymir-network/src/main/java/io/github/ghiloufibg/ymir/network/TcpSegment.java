package io.github.ghiloufibg.ymir.network;

import java.nio.ByteBuffer;
import java.util.Optional;

/**
 * A TCP segment (RFC 9293, section 3.1). Sequence numbers wrap around, so only their differences
 * mean anything.
 *
 * @param largestSegment the option of this name, or 0 without it
 */
record TcpSegment(
    int sourcePort,
    int destinationPort,
    int sequence,
    int acknowledgment,
    int flags,
    int window,
    int largestSegment,
    ByteBuffer data) {
  static final int FIN = 1;
  static final int SYN = 2;
  static final int RST = 4;
  static final int PSH = 8;
  static final int ACK = 16;

  private static final int HEADER_SIZE = 20;
  private static final int OPTION_END = 0;
  private static final int OPTION_PADDING = 1;
  private static final int OPTION_LARGEST_SEGMENT = 2;
  private static final int LARGEST_SEGMENT_SIZE = 4;

  static Optional<TcpSegment> parse(final Ipv4Packet packet) {
    final ByteBuffer segment = packet.payload();
    if (segment.remaining() < HEADER_SIZE) {
      return Optional.empty();
    }
    final int headerSize = (segment.get(12) >>> 4 & 0xF) * 4;
    if (headerSize < HEADER_SIZE
        || headerSize > segment.remaining()
        || Checksum.of(packet.source(), packet.destination(), Ipv4Packet.TCP, segment) != 0) {
      return Optional.empty();
    }
    return Optional.of(
        new TcpSegment(
            Short.toUnsignedInt(segment.getShort(0)),
            Short.toUnsignedInt(segment.getShort(2)),
            segment.getInt(4),
            segment.getInt(8),
            segment.get(13) & 0x3F,
            Short.toUnsignedInt(segment.getShort(14)),
            largestSegment(segment.slice(HEADER_SIZE, headerSize - HEADER_SIZE)),
            segment.slice(headerSize, segment.remaining() - headerSize)));
  }

  private static int largestSegment(final ByteBuffer options) {
    while (options.hasRemaining()) {
      final int kind = options.get();
      if (kind == OPTION_END) {
        return 0;
      }
      if (kind == OPTION_PADDING) {
        continue;
      }
      final int size = options.hasRemaining() ? Byte.toUnsignedInt(options.get()) : 0;
      if (size < 2 || size - 2 > options.remaining()) {
        return 0;
      }
      if (kind == OPTION_LARGEST_SEGMENT && size == LARGEST_SEGMENT_SIZE) {
        return Short.toUnsignedInt(options.getShort());
      }
      options.position(options.position() + size - 2);
    }
    return 0;
  }

  boolean has(final int flag) {
    return (flags & flag) != 0;
  }

  /** How far the segment advances the sequence number. */
  int length() {
    return data.remaining() + (has(SYN) ? 1 : 0) + (has(FIN) ? 1 : 0);
  }

  Ipv4Packet toPacket(final int source, final int destination) {
    final int headerSize = HEADER_SIZE + (largestSegment == 0 ? 0 : LARGEST_SEGMENT_SIZE);
    final ByteBuffer segment =
        ByteBuffer.allocate(headerSize + data.remaining())
            .putShort((short) sourcePort)
            .putShort((short) destinationPort)
            .putInt(sequence)
            .putInt(acknowledgment)
            .put((byte) (headerSize / 4 << 4))
            .put((byte) flags)
            .putShort((short) window)
            .putInt(0);
    if (largestSegment != 0) {
      segment
          .put((byte) OPTION_LARGEST_SEGMENT)
          .put((byte) LARGEST_SEGMENT_SIZE)
          .putShort((short) largestSegment);
    }
    segment.put(data.duplicate()).flip();
    segment.putShort(16, (short) Checksum.of(source, destination, Ipv4Packet.TCP, segment));
    return new Ipv4Packet(source, destination, Ipv4Packet.TCP, segment);
  }
}
