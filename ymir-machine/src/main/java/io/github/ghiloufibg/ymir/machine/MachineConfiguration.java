package io.github.ghiloufibg.ymir.machine;

import io.github.ghiloufibg.ymir.core.YmirConfigurationException;
import io.github.ghiloufibg.ymir.cpu.Engine;

/**
 * How to build a machine.
 *
 * @param ramSize in bytes
 * @param harts how many there are
 * @param tlbEnabled off only to check that the TLB does not change behaviour
 */
public record MachineConfiguration(
    long ramSize, int harts, ClockMode clockMode, boolean tlbEnabled, Engine engine) {
  public static final long DEFAULT_RAM_SIZE = 256L << 20;

  /** As many as the kernel of scripts/build-linux.sh supports. */
  private static final int MOST_HARTS = 8;

  private static final long SMALLEST_RAM = 1L << 20;
  private static final long LARGEST_RAM = 64L << 30;

  public MachineConfiguration {
    if (ramSize < SMALLEST_RAM || ramSize > LARGEST_RAM || ramSize % 4096 != 0) {
      throw new YmirConfigurationException(
          "RAM must be between 1 MiB and 64 GiB, in whole pages, but is " + ramSize + " bytes");
    }
    if (harts < 1 || harts > MOST_HARTS) {
      throw new YmirConfigurationException(
          "There must be between 1 and " + MOST_HARTS + " harts, but not " + harts);
    }
  }

  public static MachineConfiguration deterministic() {
    return new MachineConfiguration(
        DEFAULT_RAM_SIZE, 1, ClockMode.DETERMINISTIC, true, Engine.COMPILER);
  }

  public MachineConfiguration withRamSize(final long size) {
    return new MachineConfiguration(size, harts, clockMode, tlbEnabled, engine);
  }

  public MachineConfiguration withHarts(final int count) {
    return new MachineConfiguration(ramSize, count, clockMode, tlbEnabled, engine);
  }

  public MachineConfiguration withClockMode(final ClockMode mode) {
    return new MachineConfiguration(ramSize, harts, mode, tlbEnabled, engine);
  }

  public MachineConfiguration withTlb(final boolean enabled) {
    return new MachineConfiguration(ramSize, harts, clockMode, enabled, engine);
  }

  public MachineConfiguration withEngine(final Engine newEngine) {
    return new MachineConfiguration(ramSize, harts, clockMode, tlbEnabled, newEngine);
  }
}
