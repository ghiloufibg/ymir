package io.github.ghiloufibg.ymir.devices;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Queue;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class VirtioNetworkTest {
  private static final int RECEIVE = 0;
  private static final int TRANSMIT = 1;
  private static final int BUFFER = 0x8000;
  private static final int HEADER_SIZE = 12;
  private static final int NEXT = 1;
  private static final int WRITABLE = 2;

  private final ArrayMemory memory = new ArrayMemory();
  private final Cable cable = new Cable();
  private boolean interrupt;
  private final VirtioNetwork device = new VirtioNetwork(cable, memory, on -> interrupt = on);
  private final int[] requests = new int[2];

  @BeforeEach
  void initializeAsTheDriverDoes() {
    write(0x070, 3);
    write(0x024, 1);
    write(0x020, 1);
    write(0x070, 11);
    for (final int queue : new int[] {RECEIVE, TRANSMIT}) {
      write(0x030, queue);
      write(0x038, 8);
      write(0x080, descriptors(queue));
      write(0x090, available(queue));
      write(0x0A0, used(queue));
      write(0x044, 1);
    }
    write(0x070, 15);
  }

  private static int descriptors(final int queue) {
    return 0x1000 + 0x3000 * queue;
  }

  private static int available(final int queue) {
    return 0x2000 + 0x3000 * queue;
  }

  private static int used(final int queue) {
    return 0x3000 + 0x3000 * queue;
  }

  private void write(final int register, final long value) {
    device.write(register, 4, value);
  }

  private void descriptor(
      final int queue, final int index, final long address, final int length, final int flags) {
    final long at = descriptors(queue) + 16L * index;
    memory.write(at, 8, address);
    memory.write(at + 8, 4, length);
    memory.write(at + 12, 2, flags);
    memory.write(at + 14, 2, index + 1);
  }

  /** Offers the chain that starts at descriptor 0. */
  private void submit(final int queue) {
    requests[queue]++;
    memory.write(available(queue) + 2, 2, requests[queue]);
    write(0x050, queue);
  }

  private long completed(final int queue) {
    return memory.read(used(queue) + 2, 2);
  }

  private static byte[] frame(final int size) {
    final byte[] frame = new byte[size];
    for (int i = 0; i < size; i++) {
      frame[i] = (byte) (i * 7 + 1);
    }
    return frame;
  }

  private byte[] read(final long address, final int size) {
    final byte[] content = new byte[size];
    for (int i = 0; i < size; i++) {
      content[i] = (byte) memory.read(address + i, 1);
    }
    return content;
  }

  private void assertStopped() {
    assertThat(device.read(0x070, 4) & 64).isNotZero();
    assertThat(interrupt).isTrue();
  }

  @Test
  void identifies_itself_and_its_address() {
    assertThat(device.read(8, 4)).isEqualTo(1);
    final long[] address = new long[6];
    Arrays.setAll(address, i -> device.read(0x100 + i, 1));
    assertThat(address).containsExactly(0x52, 0x54, 0x00, 0x12, 0x34, 0x56);
  }

  @Test
  void sends_a_frame_gathered_from_several_buffers() {
    final byte[] frame = frame(100);
    for (int i = 0; i < frame.length; i++) {
      memory.write(BUFFER + HEADER_SIZE + i, 1, frame[i]);
    }
    descriptor(TRANSMIT, 0, BUFFER, 5, NEXT);
    descriptor(TRANSMIT, 1, BUFFER + 5, 20, NEXT);
    descriptor(TRANSMIT, 2, BUFFER + 25, HEADER_SIZE + 100 - 25, 0);

    submit(TRANSMIT);

    assertThat(cable.sent).containsExactly(frame);
    assertThat(completed(TRANSMIT)).isEqualTo(1);
    assertThat(interrupt).isTrue();
  }

  @Test
  void a_frame_that_is_too_long_is_dropped() {
    descriptor(TRANSMIT, 0, BUFFER, HEADER_SIZE + NetworkLink.MAX_FRAME_SIZE + 1, 0);

    submit(TRANSMIT);

    assertThat(cable.sent).isEmpty();
    assertThat(completed(TRANSMIT)).isEqualTo(1);
  }

  @Test
  void delivers_a_frame_scattered_over_several_buffers() {
    final byte[] frame = frame(60);
    cable.waiting.add(frame);
    descriptor(RECEIVE, 0, BUFFER, HEADER_SIZE, NEXT | WRITABLE);
    descriptor(RECEIVE, 1, BUFFER + 0x100, 10, NEXT | WRITABLE);
    descriptor(RECEIVE, 2, BUFFER + 0x200, 1000, WRITABLE);

    submit(RECEIVE);

    assertThat(read(BUFFER, HEADER_SIZE)).containsExactly(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 0);
    assertThat(read(BUFFER + 0x100, 10)).isEqualTo(Arrays.copyOf(frame, 10));
    assertThat(read(BUFFER + 0x200, 50)).isEqualTo(Arrays.copyOfRange(frame, 10, 60));
    assertThat(memory.read(used(RECEIVE) + 8, 4)).isEqualTo(HEADER_SIZE + 60);
    assertThat(interrupt).isTrue();
  }

  @Test
  void frames_wait_until_the_guest_has_room() {
    cable.waiting.add(frame(60));
    device.update();
    assertThat(cable.waiting).hasSize(1);
    assertThat(interrupt).isFalse();

    descriptor(RECEIVE, 0, BUFFER, 2000, WRITABLE);
    submit(RECEIVE);
    assertThat(cable.waiting).isEmpty();
    assertThat(completed(RECEIVE)).isEqualTo(1);
  }

  @Test
  void a_frame_that_arrives_later_is_delivered_by_an_update() {
    descriptor(RECEIVE, 0, BUFFER, 2000, WRITABLE);
    submit(RECEIVE);
    assertThat(completed(RECEIVE)).isZero();

    cable.waiting.add(frame(60));
    device.update();

    assertThat(completed(RECEIVE)).isEqualTo(1);
  }

  @Test
  void nothing_is_delivered_before_the_driver_has_started() {
    write(0x070, 0);
    initializeAsTheDriverDoes();
    write(0x070, 11); // Without DRIVER_OK.
    descriptor(RECEIVE, 0, BUFFER, 2000, WRITABLE);
    memory.write(available(RECEIVE) + 2, 2, 1);
    cable.waiting.add(frame(60));

    device.update();

    assertThat(cable.waiting).hasSize(1);
    assertThat(completed(RECEIVE)).isZero();
  }

  @Test
  void a_receive_buffer_that_is_too_small_stops_the_device() {
    cable.waiting.add(frame(60));
    descriptor(RECEIVE, 0, BUFFER, HEADER_SIZE + 59, WRITABLE);

    submit(RECEIVE);

    assertStopped();
  }

  @Test
  void a_receive_buffer_that_is_not_writable_stops_the_device() {
    cable.waiting.add(frame(60));
    descriptor(RECEIVE, 0, BUFFER, 2000, 0);

    submit(RECEIVE);

    assertStopped();
  }

  @Test
  void a_transmission_without_a_header_stops_the_device() {
    descriptor(TRANSMIT, 0, BUFFER, HEADER_SIZE - 1, 0);

    submit(TRANSMIT);

    assertStopped();
    submit(RECEIVE); // Is ignored now.
    assertThat(completed(RECEIVE)).isZero();
  }

  @Test
  void a_queue_that_does_not_exist_is_ignored() {
    for (final int queue : new int[] {2, -1}) {
      write(0x050, queue);
      write(0x030, queue);
      assertThat(device.read(0x034, 4)).isZero();
      write(0x044, 1);
      assertThat(device.read(0x044, 4)).isZero();
    }
  }

  private static final class Cable implements NetworkLink {
    private final List<byte[]> sent = new ArrayList<>();
    private final Queue<byte[]> waiting = new ArrayDeque<>();

    @Override
    public void send(final byte[] frame) {
      sent.add(frame);
    }

    @Override
    public byte[] receive() {
      return waiting.poll();
    }

    @Override
    public void onArrival(final Runnable action) {}

    @Override
    public void close() {}
  }
}
