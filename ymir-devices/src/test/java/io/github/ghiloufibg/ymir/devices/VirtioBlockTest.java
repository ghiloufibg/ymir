package io.github.ghiloufibg.ymir.devices;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.ghiloufibg.ymir.core.PhysicalMemory;
import io.github.ghiloufibg.ymir.core.YmirDeviceException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class VirtioBlockTest {
  private static final int DESCRIPTORS = 0x1000;
  private static final int AVAILABLE = 0x2000;
  private static final int USED = 0x3000;
  private static final int HEADER = 0x4000;
  private static final int DATA = 0x5000;
  private static final int RESULT = 0x6000;
  private static final int NEXT = 1;
  private static final int WRITABLE = 2;
  private static final int READ_REQUEST = 0;
  private static final int WRITE_REQUEST = 1;

  private final ArrayMemory memory = new ArrayMemory();
  private final ArrayStorage storage = new ArrayStorage();
  private boolean interrupt;
  private final VirtioBlock device = new VirtioBlock(storage, memory, on -> interrupt = on);
  private int requests;

  @BeforeEach
  void initializeAsTheDriverDoes() {
    write(0x070, 3);
    write(0x024, 1);
    write(0x020, 1);
    write(0x070, 11);
    assertThat(device.read(0x070, 4)).isEqualTo(11);
    write(0x038, 8);
    write(0x080, DESCRIPTORS);
    write(0x090, AVAILABLE);
    write(0x0A0, USED);
    write(0x044, 1);
    assertThat(device.read(0x044, 4)).isEqualTo(1);
    write(0x070, 15);
    memory.write(RESULT, 1, 0xFF);
  }

  private void write(final int register, final long value) {
    device.write(register, 4, value);
  }

  private void descriptor(
      final int index, final long address, final int length, final int flags, final int next) {
    final long at = DESCRIPTORS + 16L * index;
    memory.write(at, 8, address);
    memory.write(at + 8, 4, length);
    memory.write(at + 12, 2, flags);
    memory.write(at + 14, 2, next);
  }

  private void request(final int type, final long sector, final int length) {
    memory.write(HEADER, 4, type);
    memory.write(HEADER + 8, 8, sector);
    descriptor(0, HEADER, 16, NEXT, 1);
    descriptor(1, DATA, length, NEXT | (type == READ_REQUEST ? WRITABLE : 0), 2);
    descriptor(2, RESULT, 1, WRITABLE, 0);
  }

  private void submit() {
    requests++;
    memory.write(AVAILABLE + 2, 2, requests);
    write(0x050, 0);
  }

  private void assertStopped() {
    submit();

    assertThat(device.read(0x070, 4) & 64).isNotZero();
    assertThat(interrupt).isTrue();
    assertThat(memory.read(USED + 2, 2)).isZero();
  }

  @Test
  void identifies_itself_and_its_capacity() {
    assertThat(device.read(0, 4)).isEqualTo(0x7472_6976);
    assertThat(device.read(4, 4)).isEqualTo(2);
    assertThat(device.read(8, 4)).isEqualTo(2);
    assertThat(device.read(0x100, 8)).isEqualTo(4);
    assertThat(device.read(0x100, 4)).isEqualTo(4);
  }

  @Test
  void reads_sectors() {
    storage.content.put(512, (byte) 0x5A);
    request(READ_REQUEST, 1, 512);

    submit();

    assertThat(memory.read(DATA, 1)).isEqualTo(0x5A);
    assertThat(memory.read(RESULT, 1)).isZero();
    assertThat(memory.read(USED + 2, 2)).isEqualTo(1);
    assertThat(memory.read(USED + 8, 4)).isEqualTo(513);
    assertThat(interrupt).isTrue();

    write(0x064, device.read(0x060, 4));
    assertThat(interrupt).isFalse();
  }

  @Test
  void writes_sectors_and_flushes() {
    memory.write(DATA, 1, 0x77);
    request(WRITE_REQUEST, 2, 1024);
    submit();
    assertThat(storage.content.get(1024)).isEqualTo((byte) 0x77);

    memory.write(HEADER, 4, 4);
    descriptor(0, HEADER, 16, NEXT, 2);
    submit();
    assertThat(storage.flushes).isEqualTo(1);
    assertThat(memory.read(RESULT, 1)).isZero();
  }

  @Test
  void requests_outside_the_disk_fail() {
    for (final long sector : new long[] {4, -1, Long.MAX_VALUE}) {
      request(READ_REQUEST, sector, 512);
      submit();
      assertThat(memory.read(RESULT, 1)).as("sector %d", sector).isEqualTo(1);
    }
  }

  @Test
  void a_host_failure_becomes_an_error_status() {
    storage.broken = true;
    request(READ_REQUEST, 0, 512);

    submit();

    assertThat(memory.read(RESULT, 1)).isEqualTo(1);
  }

  @Test
  void unknown_requests_are_unsupported() {
    request(99, 0, 512);

    submit();

    assertThat(memory.read(RESULT, 1)).isEqualTo(2);
  }

  @Test
  void a_descriptor_outside_memory_stops_the_device() {
    request(READ_REQUEST, 0, 512);
    descriptor(1, Long.MAX_VALUE - 10, 512, NEXT | WRITABLE, 2);
    assertStopped();
  }

  @Test
  void a_negative_length_stops_the_device() {
    request(READ_REQUEST, 0, -512);
    assertStopped();
  }

  @Test
  void a_descriptor_loop_stops_the_device() {
    descriptor(0, HEADER, 16, NEXT, 0);
    assertStopped();
  }

  @Test
  void a_descriptor_number_out_of_range_stops_the_device() {
    descriptor(0, HEADER, 16, NEXT, 8);
    assertStopped();
  }

  @Test
  void a_request_without_a_status_byte_stops_the_device() {
    descriptor(0, HEADER, 16, 0, 0);
    assertStopped();
  }

  @Test
  void a_stopped_device_works_again_after_a_reset() {
    descriptor(0, HEADER, 16, 0, 0);
    assertStopped();

    write(0x070, 0);
    assertThat(interrupt).isFalse();
    requests = 0;
    memory.write(AVAILABLE + 2, 2, 0);
    initializeAsTheDriverDoes();
    reads_sectors();
  }

  @Test
  void features_not_offered_are_refused() {
    write(0x070, 0);
    write(0x024, 0);
    write(0x020, 1 << 5);
    write(0x070, 11);

    assertThat(device.read(0x070, 4) & 8).isZero();
  }

  @Test
  void a_queue_outside_memory_does_not_become_ready() {
    write(0x070, 0);
    write(0x084, 1);
    write(0x044, 1);

    assertThat(device.read(0x044, 4)).isZero();
  }

  private static final class ArrayStorage implements BlockStorage {
    private final ByteBuffer content = ByteBuffer.allocate(2048);
    private int flushes;
    private boolean broken;

    @Override
    public long size() {
      return content.capacity();
    }

    @Override
    public void read(final long position, final ByteBuffer target) {
      if (broken) {
        throw new YmirDeviceException("broken");
      }
      target.put(content.slice((int) position, target.remaining()));
    }

    @Override
    public void write(final long position, final ByteBuffer source) {
      content.slice((int) position, source.remaining()).put(source);
    }

    @Override
    public void flush() {
      flushes++;
    }

    @Override
    public void close() {}
  }

  private static final class ArrayMemory implements PhysicalMemory {
    private final ByteBuffer bytes = ByteBuffer.allocate(0x1_0000).order(ByteOrder.LITTLE_ENDIAN);

    @Override
    public long base() {
      return 0;
    }

    @Override
    public long size() {
      return bytes.capacity();
    }

    @Override
    public long read(final long address, final int size) {
      long value = 0;
      for (int i = size - 1; i >= 0; i--) {
        value = value << 8 | Byte.toUnsignedLong(bytes.get((int) address + i));
      }
      return value;
    }

    @Override
    public void write(final long address, final int size, final long value) {
      for (int i = 0; i < size; i++) {
        bytes.put((int) address + i, (byte) (value >>> (8 * i)));
      }
    }

    @Override
    public void readBytes(final long address, final ByteBuffer target) {
      target.put(bytes.slice((int) address, target.remaining()));
    }

    @Override
    public void writeBytes(final long address, final ByteBuffer source) {
      bytes.slice((int) address, source.remaining()).put(source);
    }
  }
}
