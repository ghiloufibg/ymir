package io.github.ghiloufibg.ymir.console;

/**
 * Recognises the keys meant for Ymir itself: Ctrl-A, then x to quit, s to save the machine, or
 * Ctrl-A to send it.
 */
final class EscapeFilter {
  enum Action {
    SEND,
    IGNORE,
    SAVE,
    QUIT
  }

  private static final byte ESCAPE = 1; // Ctrl-A

  private boolean escaped;

  Action accept(final byte key) {
    if (!escaped) {
      escaped = key == ESCAPE;
      return escaped ? Action.IGNORE : Action.SEND;
    }
    escaped = false;
    return switch (key) {
      case ESCAPE -> Action.SEND;
      case 'x', 'X' -> Action.QUIT;
      case 's', 'S' -> Action.SAVE;
      default -> Action.IGNORE;
    };
  }
}
