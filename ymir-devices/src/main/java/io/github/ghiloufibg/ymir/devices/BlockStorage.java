package io.github.ghiloufibg.ymir.devices;

import java.nio.ByteBuffer;

/** What a virtual disk stores its data in. Failures are {@code YmirDeviceException}s. */
public interface BlockStorage extends AutoCloseable {
  long size();

  /** Fills the buffer from this byte position. */
  void read(long position, ByteBuffer target);

  void write(long position, ByteBuffer source);

  void flush();

  @Override
  void close();
}
