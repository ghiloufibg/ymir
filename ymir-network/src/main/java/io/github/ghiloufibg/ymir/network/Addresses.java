package io.github.ghiloufibg.ymir.network;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.nio.ByteBuffer;

/** The guest's network, with the addresses that QEMU uses. An IPv4 address is an int. */
final class Addresses {
  static final int NETMASK = 0xFFFF_FF00;
  static final int GATEWAY = 0x0A00_0202; // 10.0.2.2, which also stands for the host itself.
  static final int NAME_SERVER = 0x0A00_0203; // 10.0.2.3
  static final int GUEST = 0x0A00_020F; // 10.0.2.15
  static final int BROADCAST = -1;

  private Addresses() {}

  static boolean isLocal(final int address) {
    return (address & NETMASK) == (GATEWAY & NETMASK);
  }

  /**
   * Whether packets to this address leave through a socket of the host. Link-local ones (RFC 3927)
   * do not: in a cloud, a service there hands out the credentials of the host.
   */
  static boolean isReachable(final int address) {
    final int first = address >>> 24;
    final boolean unicast = first != 0 && first != 127 && first < 224;
    final boolean linkLocal = address >>> 16 == 0xA9FE;
    return address == GATEWAY || unicast && !linkLocal && !isLocal(address);
  }

  static InetSocketAddress onHost(final int address, final int port) {
    if (address == GATEWAY) {
      return new InetSocketAddress(InetAddress.getLoopbackAddress(), port);
    }
    try {
      final byte[] bytes = ByteBuffer.allocate(4).putInt(address).array();
      return new InetSocketAddress(InetAddress.getByAddress(bytes), port);
    } catch (final UnknownHostException e) {
      throw new IllegalStateException("Four bytes are always an address", e);
    }
  }
}
