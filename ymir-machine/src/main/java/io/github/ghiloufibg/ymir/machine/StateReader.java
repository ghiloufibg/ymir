package io.github.ghiloufibg.ymir.machine;

import io.github.ghiloufibg.ymir.core.StateTransfer;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Queue;

/** Returns recorded state. */
final class StateReader implements StateTransfer {
  private final DataInputStream input;

  StateReader(final DataInputStream input) {
    this.input = input;
  }

  @Override
  public long value(final long current) {
    try {
      return input.readLong();
    } catch (final IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  @Override
  public int value(final int current) {
    return (int) value((long) current);
  }

  @Override
  public boolean value(final boolean current) {
    return value(0L) != 0;
  }

  @Override
  public void values(final long[] current) {
    for (int i = 0; i < current.length; i++) {
      current[i] = value(current[i]);
    }
  }

  @Override
  public void values(final int[] current) {
    for (int i = 0; i < current.length; i++) {
      current[i] = value(current[i]);
    }
  }

  @Override
  public void values(final byte[] current) {
    try {
      input.readFully(current);
    } catch (final IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  @Override
  public void values(final Queue<Byte> current) {
    current.clear();
    final int size = value(0);
    for (int i = 0; i < size; i++) {
      current.add((byte) value(0));
    }
  }
}
