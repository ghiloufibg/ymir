package io.github.ghiloufibg.ymir.memory;

import io.github.ghiloufibg.ymir.core.PhysicalMemory;
import io.github.ghiloufibg.ymir.core.YmirConfigurationException;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Guest RAM, outside the Java heap. */
public final class Ram implements PhysicalMemory, AutoCloseable {
  public static final ValueLayout.OfByte BYTE = ValueLayout.JAVA_BYTE;
  public static final ValueLayout.OfShort SHORT =
      ValueLayout.JAVA_SHORT_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);
  public static final ValueLayout.OfInt INT =
      ValueLayout.JAVA_INT_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);
  public static final ValueLayout.OfLong LONG =
      ValueLayout.JAVA_LONG_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);

  private static final long PAGE_SIZE = 4096;

  private final long base;
  private final Arena arena;
  private final MemorySegment segment;
  private final DecodedPages decodedPages;

  public Ram(final long base, final long size) {
    if (size <= 0 || size % PAGE_SIZE != 0) {
      throw new YmirConfigurationException(
          "RAM size must be a positive multiple of 4 KiB: " + size);
    }
    this.base = base;
    this.arena = Arena.ofShared();
    this.segment = arena.allocate(size, PAGE_SIZE);
    this.decodedPages = new DecodedPages(size);
  }

  /** Direct access, for reads, and for writes that also tell {@link #decodedPages()}. */
  public MemorySegment segment() {
    return segment;
  }

  public DecodedPages decodedPages() {
    return decodedPages;
  }

  @Override
  public long base() {
    return base;
  }

  @Override
  public long size() {
    return segment.byteSize();
  }

  /** Reads 1, 2, 4 or 8 bytes, zero-extended. */
  @Override
  public long read(final long address, final int size) {
    final long offset = address - base;
    return switch (size) {
      case 1 -> Byte.toUnsignedLong(segment.get(BYTE, offset));
      case 2 -> Short.toUnsignedLong(segment.get(SHORT, offset));
      case 4 -> Integer.toUnsignedLong(segment.get(INT, offset));
      default -> segment.get(LONG, offset);
    };
  }

  @Override
  public void write(final long address, final int size, final long value) {
    final long offset = address - base;
    decodedPages.written(offset, size);
    switch (size) {
      case 1 -> segment.set(BYTE, offset, (byte) value);
      case 2 -> segment.set(SHORT, offset, (short) value);
      case 4 -> segment.set(INT, offset, (int) value);
      default -> segment.set(LONG, offset, value);
    }
  }

  @Override
  public void readBytes(final long address, final ByteBuffer target) {
    target.put(segment.asSlice(address - base, target.remaining()).asByteBuffer());
  }

  @Override
  public void writeBytes(final long address, final ByteBuffer source) {
    if (source.hasRemaining()) {
      decodedPages.written(address - base, source.remaining());
      segment.asSlice(address - base, source.remaining()).asByteBuffer().put(source);
    }
  }

  @Override
  public void close() {
    arena.close();
  }
}
