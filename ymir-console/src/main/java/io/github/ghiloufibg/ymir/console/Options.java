package io.github.ghiloufibg.ymir.console;

import io.github.ghiloufibg.ymir.core.YmirConfigurationException;
import io.github.ghiloufibg.ymir.cpu.Engine;
import io.github.ghiloufibg.ymir.machine.BootImages;
import io.github.ghiloufibg.ymir.machine.ClockMode;
import io.github.ghiloufibg.ymir.machine.MachineConfiguration;
import java.nio.file.Path;
import java.util.Iterator;
import java.util.List;
import java.util.Optional;

/**
 * The command line.
 *
 * @param images what to boot, which is optional only when restoring a snapshot
 * @param machine ignored when restoring, except for the engine
 * @param network ignored when restoring
 * @param snapshot where to save the machine
 */
record Options(
    Optional<BootImages> images,
    MachineConfiguration machine,
    Optional<Path> disk,
    boolean network,
    Optional<Path> restore,
    Path snapshot,
    boolean debug,
    Optional<Path> symbols,
    Optional<Path> trace,
    Optional<String> until,
    boolean verbose) {
  static final String USAGE =
      """
      Usage: java -jar ymir-console.jar --firmware FILE --kernel FILE [options]
             java -jar ymir-console.jar --restore FILE [options]
        --firmware FILE    OpenSBI fw_dynamic image
        --kernel FILE      kernel image
        --disk FILE        raw disk image, attached as /dev/vda
        --initrd FILE      initial RAM disk
        --append TEXT      kernel command line
        --network          attach a network card. The guest can reach what the host can, and
                           10.0.2.2 is the host itself
        --memory MIB       RAM size, 256 by default
        --harts N          number of harts (cores), 1 by default and at most 8. They take turns on
                           one core of the host, so more of them are not faster
        --deterministic    let time follow executed instructions instead of the host's clock
        --restore FILE     go on from a snapshot. If it has a disk, --disk names the image: a file
                           that does not exist is created, one that exists must be unchanged
        --snapshot FILE    where Ctrl-A s saves the machine, ymir.snapshot by default
        --interpret        never compile guest code to Java bytecode
        --until TEXT       stop when the guest prints this, and report the speed
        --debug            start in the debugger
        --symbols FILE     System.map of the kernel, for the debugger
        --trace FILE       write every instruction in the format of Spike
        --verbose          log what the devices do
      While the guest runs, Ctrl-A x quits, Ctrl-A s saves a snapshot, and Ctrl-A Ctrl-A
      sends one Ctrl-A.
      """;

  private static final String ON_DISK = "console=ttyS0 root=/dev/vda rw init=/init";
  private static final String IN_MEMORY = "console=ttyS0";

  static Options parse(final List<String> arguments) {
    Path firmware = null;
    Path kernel = null;
    Path disk = null;
    Path initrd = null;
    Path symbols = null;
    Path trace = null;
    String commandLine = null;
    String until = null;
    Path restore = null;
    Path snapshot = Path.of("ymir.snapshot");
    Long memory = null;
    Integer harts = null;
    boolean network = false;
    boolean deterministic = false;
    Engine engine = Engine.COMPILER;
    boolean debug = false;
    boolean verbose = false;

    final Iterator<String> remaining = arguments.iterator();
    while (remaining.hasNext()) {
      final String option = remaining.next();
      switch (option) {
        case "--firmware" -> firmware = Path.of(value(option, remaining));
        case "--kernel" -> kernel = Path.of(value(option, remaining));
        case "--disk" -> disk = Path.of(value(option, remaining));
        case "--initrd" -> initrd = Path.of(value(option, remaining));
        case "--symbols" -> symbols = Path.of(value(option, remaining));
        case "--trace" -> trace = Path.of(value(option, remaining));
        case "--append" -> commandLine = value(option, remaining);
        case "--until" -> until = value(option, remaining);
        case "--memory" -> memory = megabytes(value(option, remaining));
        case "--harts" -> harts = harts(value(option, remaining));
        case "--network" -> network = true;
        case "--deterministic" -> deterministic = true;
        case "--restore" -> restore = Path.of(value(option, remaining));
        case "--snapshot" -> snapshot = Path.of(value(option, remaining));
        case "--interpret" -> engine = Engine.INTERPRETER;
        case "--debug" -> debug = true;
        case "--verbose" -> verbose = true;
        default -> throw new YmirConfigurationException("Unknown option: " + option);
      }
    }
    if (restore != null && (memory != null || harts != null || deterministic || network)) {
      throw new YmirConfigurationException(
          "--memory, --harts, --deterministic and --network come from the snapshot when restoring");
    }
    if (network && deterministic) {
      throw new YmirConfigurationException(
          "--network cannot be used with --deterministic, since the network is never the same");
    }
    final boolean bootable = firmware != null && kernel != null;
    if (!bootable && (restore == null || firmware != null || kernel != null)) {
      throw new YmirConfigurationException("--firmware and --kernel are needed");
    }
    if (commandLine == null) {
      commandLine = disk == null ? IN_MEMORY : ON_DISK;
    }
    return new Options(
        bootable
            ? Optional.of(
                new BootImages(firmware, kernel, Optional.ofNullable(initrd), commandLine))
            : Optional.empty(),
        new MachineConfiguration(
            memory == null ? MachineConfiguration.DEFAULT_RAM_SIZE : memory,
            harts == null ? 1 : harts,
            deterministic ? ClockMode.DETERMINISTIC : ClockMode.REAL_TIME,
            true,
            engine),
        Optional.ofNullable(disk),
        network,
        Optional.ofNullable(restore),
        snapshot,
        debug,
        Optional.ofNullable(symbols),
        Optional.ofNullable(trace),
        Optional.ofNullable(until),
        verbose);
  }

  private static String value(final String option, final Iterator<String> remaining) {
    if (!remaining.hasNext()) {
      throw new YmirConfigurationException(option + " needs a value");
    }
    return remaining.next();
  }

  private static int harts(final String text) {
    try {
      return Integer.parseInt(text);
    } catch (final NumberFormatException e) {
      throw new YmirConfigurationException("Not a number of harts: " + text, e);
    }
  }

  private static long megabytes(final String text) {
    try {
      return Math.multiplyExact(Long.parseLong(text), 1L << 20);
    } catch (final NumberFormatException | ArithmeticException e) {
      throw new YmirConfigurationException("Not a memory size in MiB: " + text, e);
    }
  }
}
