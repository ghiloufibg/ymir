package io.github.ghiloufibg.ymir.network;

import java.nio.ByteBuffer;
import java.nio.channels.Selector;
import java.util.Arrays;
import java.util.function.Consumer;

/**
 * The only neighbour on the guest's Ethernet. It answers for the addresses of the gateway and the
 * name server, and passes everything else on. It only does something when called, on one thread.
 */
final class Gateway {
  private static final int ETHERNET_HEADER_SIZE = 14;
  private static final int MAC_SIZE = 6;
  private static final int TYPE_IPV4 = 0x0800;
  private static final int TYPE_ARP = 0x0806;

  private static final int ARP_SIZE = 28;
  private static final long ARP_IPV4_OVER_ETHERNET = 0x0001_0800_0604L;
  private static final int ARP_REQUEST = 1;
  private static final int ARP_REPLY = 2;

  private static final int ECHO_REQUEST = 8;
  private static final int ECHO_REPLY = 0;
  private static final int ECHO_HEADER_SIZE = 8;

  private static final byte[] MAC = {0x52, 0x55, 0x0A, 0x00, 0x02, 0x02};

  /** Resolves a name on another thread, and later passes the response back on this one. */
  interface NameService {
    void answer(ByteBuffer query, Consumer<ByteBuffer> response);
  }

  private final Consumer<byte[]> output;
  private final NameService names;
  private final TcpRelay tcp;
  private final UdpRelay udp;
  private final byte[] guestMac = new byte[MAC_SIZE];

  Gateway(final Selector selector, final Consumer<byte[]> output, final NameService names) {
    this.output = output;
    this.names = names;
    this.tcp = new TcpRelay(selector, this::send);
    this.udp = new UdpRelay(selector, this::send);
    Arrays.fill(guestMac, (byte) -1); // Broadcast, until it is known.
  }

  void receive(final byte[] frame) {
    if (frame.length < ETHERNET_HEADER_SIZE) {
      return;
    }
    final ByteBuffer data = ByteBuffer.wrap(frame);
    data.get(MAC_SIZE, guestMac);
    final int type = Short.toUnsignedInt(data.getShort(2 * MAC_SIZE));
    final ByteBuffer content =
        data.slice(ETHERNET_HEADER_SIZE, frame.length - ETHERNET_HEADER_SIZE);
    if (type == TYPE_ARP) {
      answerArp(content);
    } else if (type == TYPE_IPV4) {
      Ipv4Packet.parse(content).ifPresent(this::receive);
    }
  }

  private void answerArp(final ByteBuffer request) {
    if (request.remaining() < ARP_SIZE
        || request.getLong(0) != (ARP_IPV4_OVER_ETHERNET << 16 | ARP_REQUEST)) {
      return;
    }
    final int wanted = request.getInt(24);
    if (wanted == Addresses.GATEWAY || wanted == Addresses.NAME_SERVER) {
      final ByteBuffer frame = frame(TYPE_ARP, ARP_SIZE);
      frame.putLong(ARP_IPV4_OVER_ETHERNET << 16 | ARP_REPLY).put(MAC).putInt(wanted);
      frame.put(request.slice(8, 10)); // The sender becomes the target.
      output.accept(frame.array());
    }
  }

  private void receive(final Ipv4Packet packet) {
    if (packet.protocol() == Ipv4Packet.UDP) {
      UdpDatagram.parse(packet).ifPresent(datagram -> receive(packet, datagram));
    } else if (packet.source() == Addresses.GUEST) {
      switch (packet.protocol()) {
        case Ipv4Packet.TCP -> tcp.receive(packet);
        case Ipv4Packet.ICMP -> answerEcho(packet);
        default -> {
          // No socket of the host could send it.
        }
      }
    }
  }

  private void receive(final Ipv4Packet packet, final UdpDatagram datagram) {
    if (datagram.destinationPort() == DhcpServer.SERVER_PORT) {
      DhcpServer.answer(datagram.data())
          .map(reply -> new UdpDatagram(DhcpServer.SERVER_PORT, DhcpServer.CLIENT_PORT, reply))
          .ifPresent(reply -> send(reply.toPacket(Addresses.GATEWAY, Addresses.BROADCAST)));
    } else if (packet.source() != Addresses.GUEST) {
      return;
    } else if (packet.destination() == Addresses.NAME_SERVER) {
      if (datagram.destinationPort() == NameServer.PORT) {
        names.answer(
            datagram.data(),
            response ->
                send(
                    new UdpDatagram(NameServer.PORT, datagram.sourcePort(), response)
                        .toPacket(Addresses.NAME_SERVER, Addresses.GUEST)));
      }
    } else {
      udp.receive(packet, datagram);
    }
  }

  /** Only for the gateway itself, since sending ICMP needs privileges on the host. */
  private void answerEcho(final Ipv4Packet packet) {
    final ByteBuffer request = packet.payload();
    final boolean isForGateway =
        packet.destination() == Addresses.GATEWAY || packet.destination() == Addresses.NAME_SERVER;
    if (!isForGateway || request.remaining() < ECHO_HEADER_SIZE || request.get(0) != ECHO_REQUEST) {
      return;
    }
    final ByteBuffer reply = ByteBuffer.allocate(request.remaining()).put(request.duplicate());
    reply.flip().put(0, (byte) ECHO_REPLY).putShort(2, (short) 0);
    reply.putShort(2, (short) Checksum.of(reply));
    send(new Ipv4Packet(packet.destination(), packet.source(), Ipv4Packet.ICMP, reply));
  }

  private void send(final Ipv4Packet packet) {
    final ByteBuffer frame = frame(TYPE_IPV4, packet.size());
    packet.writeTo(frame);
    output.accept(frame.array());
  }

  private ByteBuffer frame(final int type, final int size) {
    return ByteBuffer.allocate(ETHERNET_HEADER_SIZE + size)
        .put(guestMac)
        .put(MAC)
        .putShort((short) type);
  }

  /** Nanoseconds until {@link #settle} has something to do, even if nothing arrives. */
  long untilTimeout() {
    return Math.min(tcp.untilTimeout(), udp.untilTimeout());
  }

  /** To be called after a round of work, and when time has passed. */
  void settle() {
    tcp.settle();
    udp.settle();
  }

  void close() {
    tcp.close();
    udp.close();
  }
}
