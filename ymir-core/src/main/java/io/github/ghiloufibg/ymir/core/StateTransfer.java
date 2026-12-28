package io.github.ghiloufibg.ymir.core;

import java.util.Queue;

/**
 * Saves or restores the state of a component. The same code does both, so that they cannot
 * disagree: when saving, each method records its argument and returns it, and when restoring, it
 * returns the recorded value instead.
 *
 * <pre>
 * counter = state.value(counter);
 * </pre>
 */
public interface StateTransfer {
  long value(long current);

  int value(int current);

  boolean value(boolean current);

  /** Replaces the content of the array when restoring. */
  void values(long[] current);

  void values(int[] current);

  void values(byte[] current);

  void values(Queue<Byte> current);
}
