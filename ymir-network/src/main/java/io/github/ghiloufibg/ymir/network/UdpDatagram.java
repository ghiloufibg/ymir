package io.github.ghiloufibg.ymir.network;

import java.nio.ByteBuffer;
import java.util.Optional;

/** The payload of a UDP packet, with its ports (RFC 768). */
record UdpDatagram(int sourcePort, int destinationPort, ByteBuffer data) {
  static final int LARGEST_DATA = Ipv4Packet.LARGEST_PAYLOAD - 8;

  private static final int HEADER_SIZE = 8;

  static Optional<UdpDatagram> parse(final Ipv4Packet packet) {
    final ByteBuffer payload = packet.payload();
    if (payload.remaining() < HEADER_SIZE) {
      return Optional.empty();
    }
    final int size = Short.toUnsignedInt(payload.getShort(4));
    if (size < HEADER_SIZE || size > payload.remaining()) {
      return Optional.empty();
    }
    final ByteBuffer datagram = payload.slice(0, size);
    final boolean hasChecksum = datagram.getShort(6) != 0;
    if (hasChecksum
        && Checksum.of(packet.source(), packet.destination(), Ipv4Packet.UDP, datagram) != 0) {
      return Optional.empty();
    }
    return Optional.of(
        new UdpDatagram(
            Short.toUnsignedInt(datagram.getShort(0)),
            Short.toUnsignedInt(datagram.getShort(2)),
            datagram.slice(HEADER_SIZE, size - HEADER_SIZE)));
  }

  Ipv4Packet toPacket(final int source, final int destination) {
    final int size = HEADER_SIZE + data.remaining();
    final ByteBuffer datagram =
        ByteBuffer.allocate(size)
            .putShort((short) sourcePort)
            .putShort((short) destinationPort)
            .putShort((short) size)
            .putShort((short) 0)
            .put(data.duplicate())
            .flip();
    final int checksum = Checksum.of(source, destination, Ipv4Packet.UDP, datagram);
    datagram.putShort(6, (short) (checksum == 0 ? 0xFFFF : checksum)); // 0 means there is none.
    return new Ipv4Packet(source, destination, Ipv4Packet.UDP, datagram);
  }
}
