package io.github.ghiloufibg.ymir.devices;

import io.github.ghiloufibg.ymir.core.YmirDeviceException;
import io.github.ghiloufibg.ymir.core.YmirImageException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** A raw disk image. */
public final class FileBlockStorage implements BlockStorage {
  private static final int SECTOR = 512;

  private final Path path;
  private final FileChannel channel;
  private final long size;

  private FileBlockStorage(final Path path, final FileChannel channel, final long size) {
    this.path = path;
    this.channel = channel;
    this.size = size;
  }

  public static FileBlockStorage open(final Path path) {
    if (!Files.isRegularFile(path)) {
      throw new YmirImageException("Disk image not found: " + path);
    }
    try {
      final long size = Files.size(path);
      if (size == 0 || size % SECTOR != 0) {
        throw new YmirImageException(
            "Disk image " + path + " is " + size + " bytes, not a multiple of 512");
      }
      final FileChannel channel =
          FileChannel.open(path, StandardOpenOption.READ, StandardOpenOption.WRITE);
      return new FileBlockStorage(path, channel, size);
    } catch (final IOException e) {
      throw new YmirImageException("Cannot open disk image " + path, e);
    }
  }

  @Override
  public long size() {
    return size;
  }

  @Override
  public void read(final long position, final ByteBuffer target) {
    try {
      long next = position;
      while (target.hasRemaining()) {
        final int count = channel.read(target, next);
        if (count < 0) {
          throw new YmirDeviceException("Disk image " + path + " was truncated while in use");
        }
        next += count;
      }
    } catch (final IOException e) {
      throw new YmirDeviceException("Cannot read disk image " + path, e);
    }
  }

  @Override
  public void write(final long position, final ByteBuffer source) {
    try {
      long next = position;
      while (source.hasRemaining()) {
        next += channel.write(source, next);
      }
    } catch (final IOException e) {
      throw new YmirDeviceException("Cannot write disk image " + path, e);
    }
  }

  @Override
  public void flush() {
    try {
      channel.force(false);
    } catch (final IOException e) {
      throw new YmirDeviceException("Cannot flush disk image " + path, e);
    }
  }

  @Override
  public void close() {
    try {
      channel.close();
    } catch (final IOException e) {
      throw new YmirDeviceException("Cannot close disk image " + path, e);
    }
  }
}
