package io.github.ghiloufibg.ymir.network;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.management.UnixOperatingSystemMXBean;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.nio.ByteBuffer;
import java.util.Optional;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;

@Timeout(value = 20, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class UserNetworkTest {
  private static final int ARP = 0x0806;
  private static final int GUEST = 0x0A00_020F;
  private static final int GATEWAY = 0x0A00_0202;
  private static final int NAME_SERVER = 0x0A00_0203;

  private final TestGuest guest = new TestGuest();

  @AfterEach
  void closeNetwork() {
    guest.close();
  }

  private void sendUdp(final int destination, final int port, final byte[] data) {
    guest.send(new UdpDatagram(5000, port, ByteBuffer.wrap(data)).toPacket(GUEST, destination));
  }

  private static ByteBuffer arpRequest(final int wanted) {
    return ByteBuffer.allocate(28)
        .putLong(0x0001_0800_0604_0001L)
        .put(TestGuest.MAC)
        .putInt(GUEST)
        .put(new byte[6])
        .putInt(wanted)
        .flip();
  }

  /** The network answers in order, so once this is answered it has seen everything before. */
  private void assertAlive() {
    guest.send(ARP, arpRequest(GATEWAY));
    assertThat(guest.receive().getShort(12)).isEqualTo((short) ARP);
  }

  @Test
  void answers_arp_only_for_its_own_addresses() {
    guest.send(ARP, arpRequest(0x0A00_0209));
    guest.send(ARP, arpRequest(NAME_SERVER));

    final ByteBuffer reply = guest.receive();

    assertThat(reply.getShort(20)).isEqualTo((short) 2);
    assertThat(reply.getInt(28)).isEqualTo(NAME_SERVER);
    assertThat(reply.getInt(38)).isEqualTo(GUEST);
    assertThat(TestGuest.bytes(reply.slice(0, 6))).isEqualTo(TestGuest.MAC);
    assertThat(guest.isSilentFor(50)).isTrue();
  }

  @Test
  void answers_a_ping() {
    final ByteBuffer request = ByteBuffer.allocate(13).put(0, (byte) 8).put(9, (byte) 77);
    request.putShort(2, (short) Checksum.of(request));
    guest.send(new Ipv4Packet(GUEST, GATEWAY, Ipv4Packet.ICMP, request));

    final Ipv4Packet reply = guest.receive(Optional::of);

    assertThat(reply.source()).isEqualTo(GATEWAY);
    assertThat(reply.payload().get(0)).isZero();
    assertThat(reply.payload().get(9)).isEqualTo((byte) 77);
    assertThat(Checksum.of(reply.payload())).isZero();
  }

  @Test
  void tells_when_a_frame_has_arrived() {
    final AtomicInteger arrivals = new AtomicInteger();
    guest.network().onArrival(arrivals::incrementAndGet);

    assertAlive();

    assertThat(arrivals).hasPositiveValue();
  }

  @Test
  void resolves_names() {
    final byte[] query = {1, 2, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0, 1, 'x', 0, 0, 1, 0, 1};
    sendUdp(NAME_SERVER, 53, query);

    final UdpDatagram answer = guest.receive(UdpDatagram::parse);

    assertThat(answer.sourcePort()).isEqualTo(53);
    assertThat(answer.destinationPort()).isEqualTo(5000);
    assertThat(answer.data().getInt(answer.data().remaining() - 4)).isEqualTo(0xC000_0207);
  }

  @Test
  void relays_datagrams_in_both_directions() throws IOException {
    try (DatagramSocket server = new DatagramSocket(0, InetAddress.getLoopbackAddress())) {
      server.setSoTimeout(10_000);
      for (final byte[] message : new byte[][] {{1, 2, 3}, new byte[1472]}) {
        sendUdp(GATEWAY, server.getLocalPort(), message);
        final DatagramPacket received = new DatagramPacket(new byte[2000], 2000);
        server.receive(received);
        assertThat(received.getLength()).isEqualTo(message.length);
        server.send(received);

        final UdpDatagram echo = guest.receive(UdpDatagram::parse);
        assertThat(echo.sourcePort()).isEqualTo(server.getLocalPort());
        assertThat(TestGuest.bytes(echo.data())).isEqualTo(message);
      }
    }
  }

  @Test
  void a_datagram_that_nobody_receives_is_lost() throws IOException {
    final int port;
    try (DatagramSocket server = new DatagramSocket(0, InetAddress.getLoopbackAddress())) {
      port = server.getLocalPort();
    }
    for (int i = 0; i < 5; i++) {
      sendUdp(GATEWAY, port, new byte[] {1});
    }
    sendUdp(0xFFFF_FFFF, 9, new byte[] {1});
    sendUdp(0x7F00_0001, 9, new byte[] {1});

    assertAlive();
  }

  @Test
  @DisabledOnOs(OS.WINDOWS)
  void many_flows_do_not_use_up_the_sockets_of_the_host() throws IOException {
    final long before = openFiles();
    try (DatagramSocket silent = new DatagramSocket(0, InetAddress.getLoopbackAddress())) {
      for (int port = 1; port <= 1000; port++) {
        guest.send(
            new UdpDatagram(port, silent.getLocalPort(), ByteBuffer.wrap(new byte[] {1}))
                .toPacket(GUEST, GATEWAY));
        if (port % 100 == 0) {
          assertAlive();
        }
      }

      assertThat(openFiles() - before).isBetween(200L, 400L);
    }
  }

  private static long openFiles() {
    return ManagementFactory.getPlatformMXBean(UnixOperatingSystemMXBean.class)
        .getOpenFileDescriptorCount();
  }

  /** Changes valid frames at random, and sends plain noise. */
  @Test
  void survives_garbage() {
    final Random random = new Random(5);
    final byte[] data = {1, 1, 6, 0, 0, 1, 0, 0, 0, 0, 0, 0, 1, 'x', 0, 0, 1, 0, 1};
    final Ipv4Packet[] valid = {
      new UdpDatagram(68, 67, ByteBuffer.allocate(300)).toPacket(0, -1),
      new UdpDatagram(5000, 53, ByteBuffer.wrap(data)).toPacket(GUEST, NAME_SERVER),
      new TcpSegment(1, 9, 5, 0, TcpSegment.SYN, 9, 1460, ByteBuffer.wrap(data))
          .toPacket(GUEST, NAME_SERVER),
      new Ipv4Packet(GUEST, GATEWAY, Ipv4Packet.ICMP, ByteBuffer.wrap(data))
    };
    for (int i = 0; i < 40_000; i++) {
      final Ipv4Packet packet = valid[random.nextInt(valid.length)];
      final ByteBuffer content = ByteBuffer.allocate(packet.size());
      packet.writeTo(content);
      final byte[] bytes = content.array();
      if (i % 4 == 0) {
        random.nextBytes(bytes);
      }
      for (int changes = random.nextInt(4); changes > 0; changes--) {
        bytes[random.nextInt(bytes.length)] = (byte) random.nextInt();
      }
      // With a correct header checksum, more of the changes get past the first check.
      if (i % 2 == 0) {
        final ByteBuffer header = ByteBuffer.wrap(bytes, 0, 20).slice().putShort(10, (short) 0);
        header.putShort(10, (short) Checksum.of(header));
      }
      final int size = random.nextInt(3) == 0 ? random.nextInt(bytes.length) : bytes.length;
      guest.send(random.nextInt(10) == 0 ? ARP : 0x0800, ByteBuffer.wrap(bytes, 0, size));
      if (i % 200 == 0) {
        TestGuest.pause(1); // Otherwise most would be lost in the queue.
        while (guest.network().receive() != null) {
          // Whatever it answered.
        }
      }
    }
    TestGuest.pause(100);
    while (guest.network().receive() != null) {
      // The rest.
    }

    assertAlive();
  }
}
