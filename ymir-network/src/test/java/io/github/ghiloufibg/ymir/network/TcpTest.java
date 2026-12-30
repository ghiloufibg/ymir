package io.github.ghiloufibg.ymir.network;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Random;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** A guest that does everything by hand, connected to a real socket. */
@Timeout(value = 20, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class TcpTest {
  private static final int GUEST = 0x0A00_020F;
  private static final int GATEWAY = 0x0A00_0202;
  private static final int PORT = 40_000;
  private static final int SYN = TcpSegment.SYN;
  private static final int ACK = TcpSegment.ACK;
  private static final int FIN = TcpSegment.FIN;
  private static final int RST = TcpSegment.RST;
  private static final byte[] NOTHING = {};

  private final TestGuest guest = new TestGuest();
  private ServerSocket server;
  private Socket host;

  /** What the guest sends and expects next. They start close to the largest number, and wrap. */
  private int sequence = -100;

  private int expected;
  private int window = 60_000;

  @BeforeEach
  void listen() throws IOException {
    server = new ServerSocket(0, 5, InetAddress.getLoopbackAddress());
  }

  @AfterEach
  void closeEverything() throws IOException {
    guest.close();
    server.close();
    if (host != null) {
      host.close();
    }
  }

  private void send(final int flags, final int at, final byte[] data) {
    guest.send(
        new TcpSegment(
                PORT, server.getLocalPort(), at, expected, flags, window, 0, ByteBuffer.wrap(data))
            .toPacket(GUEST, GATEWAY));
  }

  private void send(final int flags, final byte[] data) {
    send(flags, sequence, data);
    sequence += data.length + ((flags & (SYN | FIN)) != 0 ? 1 : 0);
  }

  private void acknowledge() {
    send(ACK, NOTHING);
  }

  private TcpSegment receive() {
    return guest.receive(TcpSegment::parse);
  }

  private void connect() throws IOException {
    send(SYN, NOTHING);
    final TcpSegment answer = receive();
    assertThat(answer.flags()).isEqualTo(SYN | ACK);
    assertThat(answer.acknowledgment()).isEqualTo(sequence);
    assertThat(answer.largestSegment()).isEqualTo(1460);
    expected = answer.sequence() + 1;
    acknowledge();
    host = server.accept();
  }

  private static byte[] randomBytes(final int size) {
    final byte[] bytes = new byte[size];
    new Random(size).nextBytes(bytes);
    return bytes;
  }

  /** Receives until this many bytes are there, acknowledging each segment. */
  private byte[] receiveInOrder(final int size) {
    final ByteArrayOutputStream received = new ByteArrayOutputStream();
    while (received.size() < size) {
      final TcpSegment segment = receive();
      if (segment.sequence() == expected && segment.data().hasRemaining()) {
        received.writeBytes(TestGuest.bytes(segment.data()));
        expected += segment.data().remaining();
        acknowledge();
      }
    }
    return received.toByteArray();
  }

  @Test
  void carries_data_in_both_directions_and_closes() throws IOException {
    connect();
    send(ACK, new byte[] {1, 2, 3});
    assertThat(host.getInputStream().readNBytes(3)).containsExactly(1, 2, 3);
    assertThat(receive().acknowledgment()).isEqualTo(sequence);

    host.getOutputStream().write(new byte[] {4, 5});
    final TcpSegment answer = receive();
    assertThat(TestGuest.bytes(answer.data())).containsExactly(4, 5);
    expected += 2;

    send(FIN | ACK, NOTHING);
    assertThat(host.getInputStream().read()).isEqualTo(-1);
    assertThat(receive().acknowledgment()).isEqualTo(sequence);

    host.getOutputStream().write(6); // The other direction is still open.
    assertThat(receive().data().get(0)).isEqualTo((byte) 6);
    expected++;
    acknowledge();
    host.close();
    assertThat(receive().has(FIN)).isTrue();
    expected++;
    acknowledge();

    TestGuest.pause(100);
    acknowledge(); // Now nobody knows this connection.
    assertThat(receive().flags()).isEqualTo(RST);
  }

  @Test
  void the_host_can_close_first() throws IOException {
    connect();
    host.shutdownOutput();
    assertThat(receive().has(FIN)).isTrue();
    expected++;
    acknowledge();

    send(ACK, new byte[] {7});
    assertThat(host.getInputStream().read()).isEqualTo(7);
    assertThat(receive().acknowledgment()).isEqualTo(sequence);
    assertThat(guest.isSilentFor(500)).isTrue(); // The end is not sent again.

    send(FIN | ACK, NOTHING);
    assertThat(host.getInputStream().read()).isEqualTo(-1);
  }

  @Test
  void a_refused_connection_is_refused_to_the_guest() throws IOException {
    server.close();

    send(SYN, NOTHING);

    final TcpSegment answer = receive();
    assertThat(answer.flags()).isEqualTo(RST | ACK);
    assertThat(answer.acknowledgment()).isEqualTo(sequence);
  }

  @Test
  void addresses_that_are_not_for_the_guest_are_refused() {
    for (final int address : new int[] {0x0A00_0203, 0x7F00_0001, 0xA9FE_A9FE, 0, -1}) {
      guest.send(
          new TcpSegment(PORT, 80, 1, 0, SYN, window, 0, ByteBuffer.wrap(NOTHING))
              .toPacket(GUEST, address));
      assertThat(receive().flags()).isEqualTo(RST | ACK);
    }
  }

  @Test
  void repeats_what_was_lost_when_the_guest_stays_silent() throws IOException {
    send(SYN, NOTHING);
    final TcpSegment lost = receive();
    assertThat(receive()).isEqualTo(lost);
    expected = lost.sequence() + 1;
    acknowledge();
    host = server.accept();

    host.getOutputStream().write(9);
    final TcpSegment first = receive();
    assertThat(receive().sequence()).isEqualTo(first.sequence());
    expected++;
    acknowledge();
    assertThat(guest.isSilentFor(1000)).isTrue();
  }

  @Test
  void repeats_soon_when_the_guest_reports_a_gap() throws IOException {
    connect();
    final byte[] data = randomBytes(10 * 1460);
    host.getOutputStream().write(data);
    assertThat(receive().sequence()).isEqualTo(expected); // Pretend that it was lost.
    final long start = System.nanoTime();
    for (int i = 0; i < 3; i++) {
      receive();
      acknowledge();
    }

    TcpSegment segment = receive();
    while (segment.sequence() != expected) {
      segment = receive();
    }

    assertThat(System.nanoTime() - start).isLessThan(250_000_000L);
    assertThat(segment.data().get(0)).isEqualTo(data[0]);
  }

  @Test
  void respects_the_window_of_the_guest() throws IOException {
    window = 2000;
    connect();
    final byte[] data = randomBytes(5000);
    host.getOutputStream().write(data);

    final TcpSegment first = receive();
    TestGuest.pause(50);
    int inFlight = first.data().remaining();
    for (byte[] frame = guest.network().receive();
        frame != null;
        frame = guest.network().receive()) {
      inFlight += frame.length - 54;
    }
    assertThat(inFlight).isBetween(1, 2000);

    assertThat(receiveInOrder(5000)).isEqualTo(data);
  }

  @Test
  void asks_a_guest_without_room_until_it_has_some() throws IOException {
    window = 0;
    connect();
    host.getOutputStream().write(new byte[] {1, 2, 3});

    for (int i = 0; i < 2; i++) {
      final TcpSegment probe = receive();
      assertThat(probe.sequence()).isEqualTo(expected);
      assertThat(TestGuest.bytes(probe.data())).containsExactly(1);
      acknowledge(); // Still no room.
    }
    window = 1000;
    acknowledge();

    assertThat(receiveInOrder(3)).containsExactly(1, 2, 3);
  }

  @Test
  void stops_a_guest_that_is_faster_than_the_host() throws IOException {
    connect();
    final byte[] part = randomBytes(1460);
    int available = 0xFFFF;
    int sent = 0;
    while (available >= part.length && sent < 100_000_000) { // Until the host's buffers are full.
      send(ACK, part);
      sent += part.length;
      final TcpSegment answer = receive();
      assertThat(answer.acknowledgment()).isEqualTo(sequence);
      available = answer.window();
    }
    assertThat(sent).isLessThan(100_000_000);
    send(FIN | ACK, part); // More than there is room for, so the end does not count yet.
    final int missing = sequence - receive().acknowledgment();
    assertThat(missing).isEqualTo(part.length - available + 1);

    host.getInputStream().readNBytes(sent);

    TcpSegment update = receive();
    while (update.window() < 0x8000) {
      update = receive();
    }
    assertThat(update.flags()).isEqualTo(ACK);
    final byte[] rest = Arrays.copyOfRange(part, available, part.length);
    send(FIN | ACK, sequence - missing, rest);
    assertThat(host.getInputStream().readAllBytes()).isEqualTo(part);
  }

  /** Linux ignores a segment, and what it acknowledges, if its number is an old one. */
  @Test
  void an_acknowledgment_has_the_number_after_everything_sent() throws IOException {
    connect();
    host.getOutputStream().write(new byte[] {1, 2, 3});
    assertThat(receive().data().remaining()).isEqualTo(3);

    send(ACK, new byte[] {4}); // It has not seen the three bytes yet.

    TcpSegment answer = receive();
    while (answer.data().hasRemaining()) {
      answer = receive();
    }
    assertThat(answer.sequence()).isEqualTo(expected + 3);
  }

  @Test
  void takes_every_byte_once() throws IOException {
    connect();
    final byte[] data = randomBytes(300);
    final int start = sequence;
    send(ACK, start + 100, Arrays.copyOfRange(data, 100, 200)); // After a gap.
    assertThat(receive().acknowledgment()).isEqualTo(start);
    send(ACK, start, Arrays.copyOfRange(data, 0, 150)); // Fills the gap, and overlaps.
    assertThat(receive().acknowledgment()).isEqualTo(start + 200);
    send(ACK, start + 100, Arrays.copyOfRange(data, 100, 300)); // Overlapping.
    assertThat(receive().acknowledgment()).isEqualTo(start + 300);
    send(ACK, start, Arrays.copyOfRange(data, 0, 300)); // A repetition.
    assertThat(receive().acknowledgment()).isEqualTo(start + 300);
    send(FIN | ACK, start + 300, NOTHING);

    assertThat(host.getInputStream().readAllBytes()).isEqualTo(data);
  }

  @Test
  void segments_in_any_order_are_put_together() throws IOException {
    connect();
    final byte[] data = randomBytes(1000);
    final int start = sequence;
    send(FIN | ACK, start + 900, Arrays.copyOfRange(data, 900, 1000));
    for (final int part : new int[] {700, 100, 500, 800, 300, 600, 200, 400, 0}) {
      send(ACK, start + part, Arrays.copyOfRange(data, part, part + 100));
    }

    assertThat(host.getInputStream().readAllBytes()).isEqualTo(data);
    TcpSegment answer = receive();
    while (answer.acknowledgment() != start + 1001) {
      answer = receive();
    }

    send(ACK, start + 1001, new byte[10]); // Nothing can come after the end.
    assertThat(receive().acknowledgment()).isEqualTo(start + 1001);
  }

  @Test
  void a_guest_cannot_make_the_host_keep_any_number_of_early_segments() throws IOException {
    connect();
    final int start = sequence;
    for (int i = 1; i <= 200; i++) {
      send(ACK, start + 10 * i, new byte[10]);
      receive();
    }

    send(ACK, start, new byte[10]);

    assertThat(receive().acknowledgment() - start).isBetween(500, 1000);
  }

  /** Three equal acknowledgments make the guest repeat what was lost without waiting. */
  @Test
  void every_segment_after_a_gap_is_answered() throws IOException {
    connect();
    for (int i = 1; i <= 20; i++) {
      send(ACK, sequence + 10 * i, new byte[10]);
    }

    for (int i = 1; i <= 20; i++) {
      assertThat(receive().acknowledgment()).isEqualTo(sequence);
    }
  }

  @Test
  void a_reset_reaches_the_other_side() throws IOException {
    connect();
    send(RST, sequence + 70_000, NOTHING); // Not for this connection.
    send(ACK, new byte[] {1});
    assertThat(host.getInputStream().read()).isEqualTo(1);
    receive();

    send(RST, NOTHING);
    assertThatThrownBy(() -> host.getInputStream().read()).isInstanceOf(SocketException.class);
  }

  @Test
  void a_reset_of_the_host_reaches_the_guest() throws IOException {
    connect();
    host.setSoLinger(true, 0);
    host.close();

    final TcpSegment answer = receive();
    assertThat(answer.has(RST)).isTrue();
    assertThat(answer.sequence()).isEqualTo(expected);
  }

  @Test
  void closing_the_network_breaks_connections() throws IOException {
    connect();

    guest.close();

    assertThatThrownBy(() -> host.getInputStream().read()).isInstanceOf(SocketException.class);
  }

  @Test
  void a_connection_from_before_a_restart_is_reset() {
    expected = 12_345;
    send(ACK, new byte[] {1});

    final TcpSegment answer = receive();

    assertThat(answer.flags()).isEqualTo(RST);
    assertThat(answer.sequence()).isEqualTo(12_345);
  }

  @Test
  void damaged_segments_are_ignored() {
    final Ipv4Packet opening =
        new TcpSegment(PORT, server.getLocalPort(), 1, 0, SYN, 1, 0, ByteBuffer.wrap(NOTHING))
            .toPacket(GUEST, GATEWAY);
    opening.payload().put(15, (byte) 9);

    guest.send(opening);

    assertThat(guest.isSilentFor(100)).isTrue();
  }
}
