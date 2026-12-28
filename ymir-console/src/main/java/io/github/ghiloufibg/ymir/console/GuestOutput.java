package io.github.ghiloufibg.ymir.console;

import java.io.PrintStream;
import java.util.function.IntConsumer;

/** Prints what the guest transmits, and watches for an expected text. */
final class GuestOutput implements IntConsumer {
  private final PrintStream target;
  private String expected = "";
  private Runnable whenFound = () -> {};
  private final StringBuilder recent = new StringBuilder();
  private boolean found;

  GuestOutput(final PrintStream target) {
    this.target = target;
  }

  /** Runs the action once, when the guest has printed this text. */
  void expect(final String text, final Runnable action) {
    expected = text;
    whenFound = action;
  }

  boolean found() {
    return found;
  }

  @Override
  public void accept(final int value) {
    target.write(value);
    target.flush();
    if (!expected.isEmpty() && !found) {
      recent.append((char) value);
      if (recent.length() > expected.length()) {
        recent.deleteCharAt(0);
      }
      found = expected.contentEquals(recent);
      if (found) {
        whenFound.run();
      }
    }
  }
}
