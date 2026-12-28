package io.github.ghiloufibg.ymir.tests;

import io.github.ghiloufibg.ymir.devices.BlockStorage;
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Map;

/** Keeps what the guest writes in memory, so that a large image needs no copy. */
final class OverlayStorage implements BlockStorage {
  private static final int SECTOR = 512;

  private final BlockStorage image;
  private final Map<Long, byte[]> written = new HashMap<>();

  OverlayStorage(final BlockStorage image) {
    this.image = image;
  }

  @Override
  public long size() {
    return image.size();
  }

  @Override
  public void read(final long position, final ByteBuffer target) {
    for (long at = position; target.hasRemaining(); at += SECTOR) {
      final byte[] sector = written.get(at);
      if (sector != null) {
        target.put(sector);
      } else {
        final ByteBuffer part = target.slice(target.position(), SECTOR);
        image.read(at, part);
        target.position(target.position() + SECTOR);
      }
    }
  }

  @Override
  public void write(final long position, final ByteBuffer source) {
    for (long at = position; source.hasRemaining(); at += SECTOR) {
      final byte[] sector = new byte[SECTOR];
      source.get(sector);
      written.put(at, sector);
    }
  }

  @Override
  public void flush() {
    // There is nothing to keep.
  }

  @Override
  public void close() {
    image.close();
  }
}
