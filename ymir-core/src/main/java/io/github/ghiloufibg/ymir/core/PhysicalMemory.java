package io.github.ghiloufibg.ymir.core;

import java.nio.ByteBuffer;

/** Guest RAM as seen by devices and loaders. Addresses are physical. */
public interface PhysicalMemory {
  long base();

  long size();

  default boolean contains(final long address, final long length) {
    final long offset = address - base();
    return offset >= 0 && length >= 0 && length <= size() && offset <= size() - length;
  }

  long read(long address, int size);

  void write(long address, int size, long value);

  void readBytes(long address, ByteBuffer target);

  void writeBytes(long address, ByteBuffer source);
}
