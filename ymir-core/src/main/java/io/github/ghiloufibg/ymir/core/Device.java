package io.github.ghiloufibg.ymir.core;

/** A memory-mapped device. Offsets are relative to the start of its region. */
public interface Device {
  long read(long offset, int size);

  void write(long offset, int size, long value);
}
