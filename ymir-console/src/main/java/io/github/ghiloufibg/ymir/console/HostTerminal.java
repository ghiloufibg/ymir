package io.github.ghiloufibg.ymir.console;

import io.github.ghiloufibg.ymir.core.YmirDeviceException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;

/**
 * Puts the terminal in raw mode, through the C library or the Windows console API, so that every
 * key reaches the guest. The original mode comes back on {@link #close} and when the JVM exits,
 * even on a signal.
 */
final class HostTerminal implements AutoCloseable {
  private static final Linker LINKER = Linker.nativeLinker();

  private final Mode mode =
      System.getProperty("os.name").startsWith("Windows") ? new WindowsConsole() : new Posix();
  private final Thread restoreOnExit = new Thread(this::restore, "ymir-terminal-restore");
  private boolean raw;

  /** Does nothing if standard input is not a terminal. */
  static HostTerminal enterRawMode() {
    final HostTerminal terminal = new HostTerminal();
    terminal.enter();
    return terminal;
  }

  private void enter() {
    if (!mode.save()) {
      return;
    }
    Runtime.getRuntime().addShutdownHook(restoreOnExit);
    raw = true;
    mode.makeRaw();
  }

  private synchronized void restore() {
    if (raw) {
      raw = false;
      mode.restore();
    }
  }

  @Override
  public void close() {
    restore();
  }

  private static MethodHandle function(
      final SymbolLookup lookup, final String name, final FunctionDescriptor descriptor) {
    return LINKER.downcallHandle(lookup.findOrThrow(name), descriptor);
  }

  private static YmirDeviceException failure(final Throwable cause) {
    return cause instanceof final YmirDeviceException known
        ? known
        : new YmirDeviceException("Cannot control the terminal", cause);
  }

  private interface Mode {
    /** Remembers the current mode, and tells whether standard input is a terminal. */
    boolean save();

    void makeRaw();

    void restore();
  }

  private static final class Posix implements Mode {
    private static final int STANDARD_INPUT = 0;
    private static final int AFTER_OUTPUT = 1; // TCSADRAIN

    /** More than struct termios takes on Linux (60 bytes) and macOS (72). */
    private static final long TERMIOS_SIZE = 256;

    private static final MethodHandle GET_ATTRIBUTES =
        function(
            LINKER.defaultLookup(),
            "tcgetattr",
            FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
    private static final MethodHandle SET_ATTRIBUTES =
        function(
            LINKER.defaultLookup(),
            "tcsetattr",
            FunctionDescriptor.of(
                ValueLayout.JAVA_INT,
                ValueLayout.JAVA_INT,
                ValueLayout.JAVA_INT,
                ValueLayout.ADDRESS));
    private static final MethodHandle MAKE_RAW =
        function(
            LINKER.defaultLookup(), "cfmakeraw", FunctionDescriptor.ofVoid(ValueLayout.ADDRESS));

    private final MemorySegment original = Arena.global().allocate(TERMIOS_SIZE, 8);

    @Override
    public boolean save() {
      try {
        return (int) GET_ATTRIBUTES.invokeExact(STANDARD_INPUT, original) == 0;
      } catch (final Throwable e) {
        throw failure(e);
      }
    }

    @Override
    public void makeRaw() {
      try (Arena arena = Arena.ofConfined()) {
        final MemorySegment modified = arena.allocate(TERMIOS_SIZE, 8);
        modified.copyFrom(original);
        MAKE_RAW.invokeExact(modified);
        if (set(modified) != 0) {
          throw new YmirDeviceException("Cannot switch the terminal to raw mode");
        }
      } catch (final Throwable e) {
        throw failure(e);
      }
    }

    @Override
    public void restore() {
      set(original);
    }

    private static int set(final MemorySegment attributes) {
      try {
        return (int) SET_ATTRIBUTES.invokeExact(STANDARD_INPUT, AFTER_OUTPUT, attributes);
      } catch (final Throwable e) {
        throw failure(e);
      }
    }
  }

  /** Windows has no termios: the console modes of the two handles do the same work. */
  private static final class WindowsConsole implements Mode {
    private static final int STANDARD_INPUT = -10;
    private static final int STANDARD_OUTPUT = -11;
    private static final int PROCESSED_INPUT = 0x1;
    private static final int LINE_INPUT = 0x2;
    private static final int ECHO_INPUT = 0x4;
    private static final int VIRTUAL_TERMINAL_INPUT = 0x200;
    private static final int PROCESSED_OUTPUT = 0x1;
    private static final int VIRTUAL_TERMINAL_PROCESSING = 0x4;

    private static final SymbolLookup KERNEL32 =
        SymbolLookup.libraryLookup("kernel32", Arena.global());
    private static final MethodHandle GET_HANDLE =
        function(
            KERNEL32,
            "GetStdHandle",
            FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.JAVA_INT));
    private static final MethodHandle GET_MODE =
        function(
            KERNEL32,
            "GetConsoleMode",
            FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
    private static final MethodHandle SET_MODE =
        function(
            KERNEL32,
            "SetConsoleMode",
            FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT));

    private MemorySegment input;
    private MemorySegment output;
    private int originalInput;
    private int originalOutput = -1;

    @Override
    public boolean save() {
      try {
        input = (MemorySegment) GET_HANDLE.invokeExact(STANDARD_INPUT);
        output = (MemorySegment) GET_HANDLE.invokeExact(STANDARD_OUTPUT);
        originalInput = get(input);
        if (originalInput == -1) {
          return false;
        }
        originalOutput = get(output);
        return true;
      } catch (final Throwable e) {
        throw failure(e);
      }
    }

    @Override
    public void makeRaw() {
      final int rawInput =
          (originalInput & ~(PROCESSED_INPUT | LINE_INPUT | ECHO_INPUT)) | VIRTUAL_TERMINAL_INPUT;
      if (set(input, rawInput) == 0) {
        throw new YmirDeviceException("Cannot switch the terminal to raw mode");
      }
      if (originalOutput != -1) {
        set(output, originalOutput | PROCESSED_OUTPUT | VIRTUAL_TERMINAL_PROCESSING);
      }
    }

    @Override
    public void restore() {
      set(input, originalInput);
      if (originalOutput != -1) {
        set(output, originalOutput);
      }
    }

    /** The mode of the console, or -1 if the handle is not one. */
    private static int get(final MemorySegment handle) throws Throwable {
      try (Arena arena = Arena.ofConfined()) {
        final MemorySegment mode = arena.allocate(ValueLayout.JAVA_INT);
        return (int) GET_MODE.invokeExact(handle, mode) == 0
            ? -1
            : mode.get(ValueLayout.JAVA_INT, 0);
      }
    }

    private static int set(final MemorySegment handle, final int mode) {
      try {
        return (int) SET_MODE.invokeExact(handle, mode);
      } catch (final Throwable e) {
        throw failure(e);
      }
    }
  }
}
