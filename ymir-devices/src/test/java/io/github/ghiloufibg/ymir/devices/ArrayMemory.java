package io.github.ghiloufibg.ymir.devices;

import io.github.ghiloufibg.ymir.core.PhysicalMemory;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

final class ArrayMemory implements PhysicalMemory {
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
