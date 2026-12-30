package io.github.ghiloufibg.ymir.console;

import io.github.ghiloufibg.ymir.core.YmirConfigurationException;
import io.github.ghiloufibg.ymir.core.YmirDeviceException;
import io.github.ghiloufibg.ymir.core.YmirImageException;
import io.github.ghiloufibg.ymir.core.YmirLog;
import io.github.ghiloufibg.ymir.cpu.Engine;
import io.github.ghiloufibg.ymir.debugger.DebuggerShell;
import io.github.ghiloufibg.ymir.debugger.SpikeTrace;
import io.github.ghiloufibg.ymir.debugger.SymbolTable;
import io.github.ghiloufibg.ymir.devices.BlockStorage;
import io.github.ghiloufibg.ymir.devices.FileBlockStorage;
import io.github.ghiloufibg.ymir.devices.NetworkLink;
import io.github.ghiloufibg.ymir.machine.BootImages;
import io.github.ghiloufibg.ymir.machine.BootLoader;
import io.github.ghiloufibg.ymir.machine.Machine;
import io.github.ghiloufibg.ymir.machine.MachineConfiguration;
import io.github.ghiloufibg.ymir.machine.SnapshotReader;
import io.github.ghiloufibg.ymir.machine.SnapshotWriter;
import io.github.ghiloufibg.ymir.machine.StopReason;
import io.github.ghiloufibg.ymir.network.UserNetwork;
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
import java.util.function.Function;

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
    if (options.restore().isEmpty()) {
      final Optional<BlockStorage> disk = options.disk().map(FileBlockStorage::open);
      return run(
          options.machine(),
          disk,
          console -> boot(options.machine(), console, disk, options.network()),
          options.network());
    }
    try (SnapshotReader snapshot = SnapshotReader.open(options.restore().get())) {
      final Engine engine = options.machine().engine();
      final Optional<BlockStorage> disk = openDisk(snapshot);
      return run(
          snapshot.configuration(engine),
          disk,
          console -> snapshot.restore(engine, console, disk, network(snapshot.hasNetwork())),
          snapshot.hasNetwork());
    }
  }

  private Optional<BlockStorage> openDisk(final SnapshotReader snapshot) {
    if (snapshot.diskSize().isEmpty()) {
      if (options.disk().isPresent()) {
        throw new YmirConfigurationException("The machine in the snapshot has no disk");
      }
      return Optional.empty();
    }
    final Path image =
        options
            .disk()
            .orElseThrow(
                () ->
                    new YmirConfigurationException(
                        "The snapshot has a disk, so --disk is needed. The file will be created"
                            + " if it does not exist"));
    return Optional.of(snapshot.openDisk(image));
  }

  /** Closes the disk at the end. */
  private int run(
      final MachineConfiguration configuration,
      final Optional<BlockStorage> disk,
      final Function<GuestOutput, Machine> firstMachine,
      final boolean hasNetwork) {
    try (PrintWriter trace = openTrace()) {
      if (options.debug()) {
        return runDebugger(firstMachine);
      }
      try (HostTerminal terminal = HostTerminal.enterRawMode()) {
        return runInteractively(configuration, disk, hasNetwork, firstMachine, trace, terminal);
      }
    } finally {
      disk.ifPresent(BlockStorage::close);
    }
  }

  private Machine boot(
      final MachineConfiguration configuration,
      final GuestOutput console,
      final Optional<BlockStorage> disk,
      final boolean hasNetwork) {
    final BootImages images =
        options
            .images()
            .orElseThrow(
                () ->
                    new YmirConfigurationException(
                        "The guest asked for a reboot, which needs --firmware and --kernel"));
    final Machine machine = new Machine(configuration, console, disk, network(hasNetwork));
    try {
      BootLoader.load(machine, configuration, images);
      return machine;
    } catch (final RuntimeException e) {
      machine.close();
      throw e;
    }
  }

  /** Every machine gets a new one, since a rebooted guest has forgotten its connections. */
  private static Optional<NetworkLink> network(final boolean wanted) {
    return wanted ? Optional.of(UserNetwork.start()) : Optional.empty();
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

  private int runDebugger(final Function<GuestOutput, Machine> firstMachine) {
    final SymbolTable symbols =
        options.symbols().map(SymbolTable::readSystemMap).orElseGet(SymbolTable::empty);
    final BufferedReader input = new BufferedReader(new InputStreamReader(System.in));
    try (Machine machine = firstMachine.apply(new GuestOutput(OUTPUT))) {
      final Optional<StopReason> reason = new DebuggerShell(machine, symbols, input, OUTPUT).run();
      return reason.map(r -> exitCode(r, machine)).orElse(0);
    }
  }

  /** Boots again whenever the guest asks for a reset. */
  private int runInteractively(
      final MachineConfiguration configuration,
      final Optional<BlockStorage> disk,
      final boolean hasNetwork,
      final Function<GuestOutput, Machine> firstMachine,
      final PrintWriter trace,
      final HostTerminal terminal) {
    final Keyboard keyboard = Keyboard.start(System.in);
    Function<GuestOutput, Machine> nextMachine = firstMachine;
    Optional<String> notice = options.restore().map(path -> "restored from " + path);
    while (true) {
      final GuestOutput console = new GuestOutput(OUTPUT);
      try (Machine machine = nextMachine.apply(console)) {
        nextMachine = output -> boot(configuration, output, disk, hasNetwork);
        options.until().ifPresent(text -> console.expect(text, machine::interrupt));
        if (options.trace().isPresent()) {
          machine.hart().setListener(new SpikeTrace(machine.hart(), trace::println));
        }
        keyboard.attach(machine);
        notice.ifPresent(Main::print); // The guest itself shows nothing until a key is pressed.
        notice = Optional.empty();
        final long firstCycle = machine.hart().control().cycles();
        final long start = System.nanoTime();
        final StopReason reason = runAndSave(machine, keyboard, console);
        keyboard.attach(null);
        if (console.found()) {
          terminal.close();
          reportSpeed(machine.hart().control().cycles() - firstCycle, System.nanoTime() - start);
        }
        if (reason != StopReason.RESET) {
          return exitCode(reason, machine);
        }
      }
    }
  }

  /** Runs until the guest stops or the user quits, saving the machine whenever the user asks. */
  private StopReason runAndSave(
      final Machine machine, final Keyboard keyboard, final GuestOutput console) {
    while (!keyboard.quitRequested()) {
      if (keyboard.takeSaveRequest()) {
        save(machine);
      }
      final StopReason reason = machine.run(Long.MAX_VALUE);
      if (reason != StopReason.INTERRUPTED || console.found()) {
        return reason;
      }
    }
    return StopReason.INTERRUPTED;
  }

  /** A failure does not stop the guest. */
  private void save(final Machine machine) {
    String message = "saved to " + options.snapshot();
    try {
      SnapshotWriter.save(machine, options.snapshot());
    } catch (final YmirImageException e) {
      message = e.getMessage();
    }
    print(message);
  }

  private static void print(final String notice) {
    System.err.print("\r\n[ymir: " + notice + "]\r\n");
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

  private static void reportSpeed(final long cycles, final long nanos) {
    System.err.printf(
        "%n%d instructions in %.2f s: %.0f million per second%n",
        cycles, nanos / 1e9, cycles * 1e3 / nanos);
  }
}
