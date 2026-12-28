package io.github.ghiloufibg.ymir.console;

import io.github.ghiloufibg.ymir.core.YmirDeviceException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;

/**
 * Puts the terminal in raw mode, through the C library, so that every key reaches the guest. The
 * original mode comes back on {@link #close} and when the JVM exits, even on a signal.
 */
final class HostTerminal implements AutoCloseable {
  private static final int STANDARD_INPUT = 0;
  private static final int AFTER_OUTPUT = 1; // TCSADRAIN

  /** More than struct termios takes on Linux (60 bytes) and macOS (72). */
  private static final long TERMIOS_SIZE = 256;

  private static final Linker LINKER = Linker.nativeLinker();
  private static final MethodHandle GET_ATTRIBUTES =
      function(
          "tcgetattr",
          FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
  private static final MethodHandle SET_ATTRIBUTES =
      function(
          "tcsetattr",
          FunctionDescriptor.of(
              ValueLayout.JAVA_INT,
              ValueLayout.JAVA_INT,
              ValueLayout.JAVA_INT,
              ValueLayout.ADDRESS));
  private static final MethodHandle MAKE_RAW =
      function("cfmakeraw", FunctionDescriptor.ofVoid(ValueLayout.ADDRESS));

  private final MemorySegment original = Arena.global().allocate(TERMIOS_SIZE, 8);
  private final Thread restoreOnExit = new Thread(this::restore, "ymir-terminal-restore");
  private boolean raw;

  private static MethodHandle function(final String name, final FunctionDescriptor descriptor) {
    return LINKER.downcallHandle(LINKER.defaultLookup().findOrThrow(name), descriptor);
  }

  /** Does nothing if standard input is not a terminal. */
  static HostTerminal enterRawMode() {
    final HostTerminal terminal = new HostTerminal();
    terminal.enter();
    return terminal;
  }

  private void enter() {
    if (get(original) != 0) {
      return;
    }
    Runtime.getRuntime().addShutdownHook(restoreOnExit);
    try (Arena arena = Arena.ofConfined()) {
      final MemorySegment modified = arena.allocate(TERMIOS_SIZE, 8);
      modified.copyFrom(original);
      MAKE_RAW.invokeExact(modified);
      raw = true;
      if (set(modified) != 0) {
        throw new YmirDeviceException("Cannot switch the terminal to raw mode");
      }
    } catch (final Throwable e) {
      throw failure(e);
    }
  }

  private static int get(final MemorySegment attributes) {
    try {
      return (int) GET_ATTRIBUTES.invokeExact(STANDARD_INPUT, attributes);
    } catch (final Throwable e) {
      throw failure(e);
    }
  }

  private static int set(final MemorySegment attributes) {
    try {
      return (int) SET_ATTRIBUTES.invokeExact(STANDARD_INPUT, AFTER_OUTPUT, attributes);
    } catch (final Throwable e) {
      throw failure(e);
    }
  }

  private static YmirDeviceException failure(final Throwable cause) {
    return cause instanceof final YmirDeviceException known
        ? known
        : new YmirDeviceException("Cannot control the terminal", cause);
  }

  private synchronized void restore() {
    if (raw) {
      raw = false;
      set(original);
    }
  }

  @Override
  public void close() {
    restore();
  }
}
