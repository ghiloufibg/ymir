package io.github.ghiloufibg.ymir.machine;

import io.github.ghiloufibg.ymir.core.StateTransfer;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Queue;

/** Records state. */
final class StateWriter implements StateTransfer {
  private final DataOutputStream output;

  StateWriter(final DataOutputStream output) {
    this.output = output;
  }

  @Override
  public long value(final long current) {
    try {
      output.writeLong(current);
      return current;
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
    value(current ? 1L : 0L);
    return current;
  }

  @Override
  public void values(final long[] current) {
    for (final long value : current) {
      value(value);
    }
  }

  @Override
  public void values(final int[] current) {
    for (final int value : current) {
      value(value);
    }
  }

  @Override
  public void values(final byte[] current) {
    try {
      output.write(current);
    } catch (final IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  @Override
  public void values(final Queue<Byte> current) {
    final List<Byte> values = List.copyOf(current); // Another thread may be adding to it.
    value(values.size());
    for (final byte value : values) {
      value((int) value);
    }
  }
}
