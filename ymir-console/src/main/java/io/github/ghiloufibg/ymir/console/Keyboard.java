package io.github.ghiloufibg.ymir.console;

import io.github.ghiloufibg.ymir.machine.Machine;
import java.io.IOException;
import java.io.InputStream;

/** Passes keys from the terminal to the guest, on a thread of its own. */
final class Keyboard {
  private final InputStream input;
  private volatile Machine machine;
  private volatile boolean quitRequested;

  private Keyboard(final InputStream input) {
    this.input = input;
  }

  static Keyboard start(final InputStream input) {
    final Keyboard keyboard = new Keyboard(input);
    Thread.ofPlatform().daemon().name("ymir-keyboard").start(keyboard::forward);
    return keyboard;
  }

  /** Connects the machine that gets the keys from now on. */
  void attach(final Machine newMachine) {
    machine = newMachine;
  }

  boolean quitRequested() {
    return quitRequested;
  }

  private void forward() {
    final EscapeFilter filter = new EscapeFilter();
    final byte[] buffer = new byte[256];
    try {
      int count = input.read(buffer);
      while (count >= 0 && !quitRequested) {
        for (int i = 0; i < count; i++) {
          switch (filter.accept(buffer[i])) {
            case SEND -> send(buffer[i]);
            case QUIT -> quit();
            case IGNORE -> {
              // A part of an escape sequence.
            }
          }
        }
        count = input.read(buffer);
      }
    } catch (final IOException e) {
      quit(); // Without a terminal, nobody could ever stop the guest.
    }
  }

  private void quit() {
    quitRequested = true;
    final Machine current = machine;
    if (current != null) {
      current.interrupt();
    }
  }

  private void send(final byte key) {
    final Machine current = machine;
    if (current != null) {
      current.type(key);
    }
  }
}
