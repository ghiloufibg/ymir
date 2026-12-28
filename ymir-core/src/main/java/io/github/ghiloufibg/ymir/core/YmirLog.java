package io.github.ghiloufibg.ymir.core;

import java.util.logging.Level;
import java.util.logging.LogManager;
import java.util.logging.Logger;

/** The single place where logging is configured. */
public final class YmirLog {
  private static final String ROOT = "io.github.ghiloufibg.ymir";

  // Held strongly: the JDK's LogManager only keeps weak references to loggers.
  private static final Logger ROOT_LOGGER = Logger.getLogger(ROOT);

  private YmirLog() {}

  public static void configure(final boolean verbose) {
    final Level level = verbose ? Level.FINE : Level.WARNING;
    ROOT_LOGGER.setLevel(level);
    for (final var handler : LogManager.getLogManager().getLogger("").getHandlers()) {
      handler.setLevel(level);
    }
  }

  public static System.Logger of(final Class<?> type) {
    return System.getLogger(type.getName());
  }
}
