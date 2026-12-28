package io.github.ghiloufibg.ymir.console;

import io.github.ghiloufibg.ymir.core.YmirConfigurationException;
import io.github.ghiloufibg.ymir.core.YmirDeviceException;
import io.github.ghiloufibg.ymir.core.YmirImageException;
import io.github.ghiloufibg.ymir.core.YmirLog;
import io.github.ghiloufibg.ymir.debugger.DebuggerShell;
import io.github.ghiloufibg.ymir.debugger.SpikeTrace;
import io.github.ghiloufibg.ymir.debugger.SymbolTable;
import io.github.ghiloufibg.ymir.devices.BlockStorage;
import io.github.ghiloufibg.ymir.devices.FileBlockStorage;
import io.github.ghiloufibg.ymir.machine.BootLoader;
import io.github.ghiloufibg.ymir.machine.Machine;
import io.github.ghiloufibg.ymir.machine.StopReason;
import java.io.BufferedReader;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

/** Runs a machine on the terminal. */
public final class Main {
  private static final int USAGE_ERROR = 2;

  /** Bytes must reach the terminal unchanged, whatever its character set. */
  private static final PrintStream OUTPUT =
      new PrintStream(new FileOutputStream(FileDescriptor.out), false);

  private final Options options;

  private Main(final Options options) {
    this.options = options;
  }

  public static void main(final String[] arguments) {
    if (arguments.length == 0 || List.of(arguments).contains("--help")) {
      System.out.print(Options.USAGE);
      return;
    }
    System.exit(run(List.of(arguments)));
  }

  /** Returns the exit code. */
  static int run(final List<String> arguments) {
    try {
      final Options options = Options.parse(arguments);
      YmirLog.configure(options.verbose());
      return new Main(options).run();
    } catch (final YmirConfigurationException e) {
      System.err.println("ymir: " + e.getMessage() + ". Try --help.");
      return USAGE_ERROR;
    } catch (final YmirImageException | YmirDeviceException e) {
      System.err.println("ymir: " + e.getMessage());
      return 1;
    }
  }

  private int run() {
    final Optional<BlockStorage> disk = options.disk().map(FileBlockStorage::open);
    try (PrintWriter trace = openTrace()) {
      if (options.debug()) {
        return runDebugger(disk);
      }
      try (HostTerminal terminal = HostTerminal.enterRawMode()) {
        return runInteractively(disk, trace, terminal);
      }
    } finally {
      disk.ifPresent(BlockStorage::close);
    }
  }

  private PrintWriter openTrace() {
    final Writer target = options.trace().map(Main::createFile).orElseGet(Writer::nullWriter);
    return new PrintWriter(target);
  }

  private static Writer createFile(final Path path) {
    try {
      return Files.newBufferedWriter(path);
    } catch (final IOException e) {
      throw new YmirImageException("Cannot write to " + path, e);
    }
  }

  private int runDebugger(final Optional<BlockStorage> disk) {
    final SymbolTable symbols =
        options.symbols().map(SymbolTable::readSystemMap).orElseGet(SymbolTable::empty);
    final BufferedReader input = new BufferedReader(new InputStreamReader(System.in));
    try (Machine machine = new Machine(options.machine(), new GuestOutput(OUTPUT), disk)) {
      BootLoader.load(machine, options.machine(), options.images());
      final Optional<StopReason> reason = new DebuggerShell(machine, symbols, input, OUTPUT).run();
      return reason.map(r -> exitCode(r, machine)).orElse(0);
    }
  }

  /** Boots again whenever the guest asks for a reset. */
  private int runInteractively(
      final Optional<BlockStorage> disk, final PrintWriter trace, final HostTerminal terminal) {
    final Keyboard keyboard = Keyboard.start(System.in);
    while (true) {
      final GuestOutput console = new GuestOutput(OUTPUT);
      try (Machine machine = new Machine(options.machine(), console, disk)) {
        options.until().ifPresent(text -> console.expect(text, machine::interrupt));
        BootLoader.load(machine, options.machine(), options.images());
        if (options.trace().isPresent()) {
          machine.hart().setListener(new SpikeTrace(machine.hart(), trace::println));
        }
        keyboard.attach(machine);
        final long start = System.nanoTime();
        final StopReason reason =
            keyboard.quitRequested() ? StopReason.INTERRUPTED : machine.run(Long.MAX_VALUE);
        keyboard.attach(null);
        if (console.found()) {
          terminal.close();
          reportSpeed(machine, System.nanoTime() - start);
        }
        if (reason != StopReason.RESET) {
          return exitCode(reason, machine);
        }
      }
    }
  }

  private static int exitCode(final StopReason reason, final Machine machine) {
    return switch (reason) {
      case FAILURE -> Math.clamp(machine.failureCode(), 1, 255);
      case IDLE -> {
        System.err.println("ymir: the guest waits for an interrupt that can never come");
        yield 1;
      }
      default -> 0;
    };
  }

  private static void reportSpeed(final Machine machine, final long nanos) {
    final long cycles = machine.hart().control().cycles();
    System.err.printf(
        "%n%d instructions in %.2f s: %.0f million per second%n",
        cycles, nanos / 1e9, cycles * 1e3 / nanos);
  }
}
