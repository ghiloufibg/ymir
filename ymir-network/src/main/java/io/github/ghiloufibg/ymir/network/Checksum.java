package io.github.ghiloufibg.ymir.network;

import java.nio.ByteBuffer;

/** The checksum of the Internet protocols (RFC 1071). */
final class Checksum {
  private static final int PSEUDO_HEADER_SIZE = 12;

  private Checksum() {}

  /** The checksum of data without one, or 0 for data that includes the correct one. */
  static int of(final ByteBuffer data) {
    return fold(sum(data));
  }

  /** The same for UDP and TCP, which include the addresses. */
  static int of(
      final int source, final int destination, final int protocol, final ByteBuffer data) {
    final ByteBuffer pseudoHeader =
        ByteBuffer.allocate(PSEUDO_HEADER_SIZE)
            .putInt(source)
            .putInt(destination)
            .putShort((short) protocol)
            .putShort((short) data.remaining())
            .flip();
    return fold(sum(pseudoHeader) + sum(data));
  }

  private static long sum(final ByteBuffer data) {
    long sum = 0;
    int at = data.position();
    for (; at + 1 < data.limit(); at += 2) {
      sum += Short.toUnsignedInt(data.getShort(at));
    }
    return at < data.limit() ? sum + (Byte.toUnsignedInt(data.get(at)) << 8) : sum;
  }

  private static int fold(final long sum) {
    long folded = sum;
    while (folded > 0xFFFF) {
      folded = (folded & 0xFFFF) + (folded >>> 16);
    }
    return (int) ~folded & 0xFFFF;
  }
}
