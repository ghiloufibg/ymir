package io.github.ghiloufibg.ymir.tests;

import io.github.ghiloufibg.ymir.devices.BlockStorage;
import io.github.ghiloufibg.ymir.devices.NetworkLink;
import io.github.ghiloufibg.ymir.machine.BootImages;
import io.github.ghiloufibg.ymir.machine.BootLoader;
import io.github.ghiloufibg.ymir.machine.Machine;
import io.github.ghiloufibg.ymir.machine.MachineConfiguration;
import io.github.ghiloufibg.ymir.machine.StopReason;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

/** Talks to a guest through its serial console. */
final class GuestSession implements AutoCloseable {
  private static final long CYCLES_BETWEEN_CHECKS = 100_000;
  private static final long DEFAULT_MAX_CYCLES = 2_000_000_000L;

  private final StringBuilder output = new StringBuilder();
  private final Machine machine;
  private final long maxCycles;
  private final boolean wakesOnOutput;
  private int read;

  GuestSession(
      final MachineConfiguration configuration,
      final Optional<BlockStorage> disk,
      final BootImages images) {
    this(configuration, disk, images, DEFAULT_MAX_CYCLES);
  }

  /**
   * @param maxCycles how long to wait for anything
   */
  GuestSession(
      final MachineConfiguration configuration,
      final Optional<BlockStorage> disk,
      final BootImages images,
      final long maxCycles) {
    this(configuration, disk, Optional.empty(), images, maxCycles);
  }

  /** With a network, time is the host's. The guest can then sleep, which takes no cycles. */
  GuestSession(
      final MachineConfiguration configuration,
      final Optional<BlockStorage> disk,
      final Optional<NetworkLink> network,
      final BootImages images,
      final long maxCycles) {
    this.maxCycles = maxCycles;
    this.wakesOnOutput = network.isPresent();
    machine = new Machine(configuration, this::print, disk, network);
    BootLoader.load(machine, configuration, images);
  }

  private void print(final int value) {
    output.append((char) value);
    if (wakesOnOutput) {
      machine().interrupt();
    }
  }

  Machine machine() {
    return machine;
  }

  String output() {
    return output.toString();
  }

  /** Runs until the text appears, and returns what was printed before it since the last call. */
  String expect(final String text) {
    final long limit = machine.hart().control().cycles() + maxCycles;
    int found = output.indexOf(text, read);
    while (found < 0) {
      final StopReason reason = machine.run(CYCLES_BETWEEN_CHECKS);
      found = output.indexOf(text, read);
      if (found < 0 && (!mayGoOn(reason) || cycles() > limit)) {
        throw new AssertionError(
            "The guest stopped (%s) or timed out before printing \"%s\". Console:%n%s"
                .formatted(reason, text, output));
      }
    }
    final String before = output.substring(read, found);
    read = found + text.length();
    return before;
  }

  private static boolean mayGoOn(final StopReason reason) {
    return reason == StopReason.CYCLE_LIMIT || reason == StopReason.INTERRUPTED;
  }

  /** Types a command and returns its output, which ends with the next prompt. */
  String command(final String line) {
    type(line + "\n");
    expect("\n"); // The echo of the command.
    return expect("# ");
  }

  void type(final String text) {
    for (final byte value : text.getBytes(StandardCharsets.UTF_8)) {
      machine.type(value);
    }
  }

  StopReason runUntilStopped() {
    return machine.run(maxCycles);
  }

  private long cycles() {
    return machine.hart().control().cycles();
  }

  @Override
  public void close() {
    machine.close();
  }
}
