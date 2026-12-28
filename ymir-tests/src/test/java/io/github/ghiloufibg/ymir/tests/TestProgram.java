package io.github.ghiloufibg.ymir.tests;

import io.github.ghiloufibg.ymir.debugger.SpikeTrace;
import io.github.ghiloufibg.ymir.machine.ElfFile;
import io.github.ghiloufibg.ymir.machine.Machine;
import io.github.ghiloufibg.ymir.machine.MachineConfiguration;
import io.github.ghiloufibg.ymir.machine.StopReason;
import io.github.ghiloufibg.ymir.memory.Ram;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * Runs a bare-metal test program until it writes to its {@code tohost} variable: 1 for success, or
 * the number of the failing test, shifted left, plus 1.
 */
final class TestProgram {
  private static final long CYCLES_BETWEEN_CHECKS = 500;
  private static final long MAX_CYCLES = 20_000_000;

  private TestProgram() {}

  /** Throws an {@link AssertionError} describing the failure, or the endless loop. */
  static void run(final Path program, final MachineConfiguration configuration) {
    run(program, configuration, machine -> {}, ram -> {}, MAX_CYCLES);
  }

  /** Also passes the final memory on, if the program succeeded. */
  static void run(
      final Path program, final MachineConfiguration configuration, final Consumer<Ram> result) {
    run(program, configuration, machine -> {}, result, MAX_CYCLES);
  }

  static List<String> trace(final Path program, final MachineConfiguration configuration) {
    final List<String> lines = new ArrayList<>();
    run(
        program,
        configuration,
        machine -> machine.hart().setListener(new SpikeTrace(machine.hart(), lines::add)),
        ram -> {},
        MAX_CYCLES);
    return lines;
  }

  static void run(
      final Path program,
      final MachineConfiguration configuration,
      final Consumer<Machine> preparation,
      final Consumer<Ram> result,
      final long maxCycles) {
    try (Machine machine = new Machine(configuration, output -> {}, Optional.empty())) {
      final ElfFile elf = ElfFile.read(program);
      final long tohost =
          elf.symbol("tohost")
              .orElseThrow(() -> new AssertionError(program + " has no tohost symbol"));
      elf.loadInto(machine.ram());
      machine.hart().setPc(elf.entry());
      preparation.accept(machine);

      long cycles = 0;
      while (machine.ram().read(tohost, 8) == 0) {
        if (cycles >= maxCycles) {
          throw new AssertionError(
              "%s did not finish within %d cycles, now at pc 0x%x"
                  .formatted(Fixtures.name(program), maxCycles, machine.hart().pc()));
        }
        final StopReason reason = machine.run(CYCLES_BETWEEN_CHECKS);
        if (reason != StopReason.CYCLE_LIMIT) {
          throw new AssertionError(Fixtures.name(program) + " stopped unexpectedly: " + reason);
        }
        cycles += CYCLES_BETWEEN_CHECKS;
      }
      final long outcome = machine.ram().read(tohost, 8);
      if (outcome != 1) {
        throw new AssertionError(
            "%s failed at test %d (tohost 0x%x)"
                .formatted(Fixtures.name(program), outcome >>> 1, outcome));
      }
      result.accept(machine.ram());
    }
  }
}
