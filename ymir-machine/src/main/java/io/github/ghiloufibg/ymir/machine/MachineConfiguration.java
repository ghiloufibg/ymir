package io.github.ghiloufibg.ymir.machine;

import io.github.ghiloufibg.ymir.core.YmirConfigurationException;
import io.github.ghiloufibg.ymir.cpu.Engine;

/**
 * How to build a machine.
 *
 * @param ramSize in bytes
 * @param tlbEnabled off only to check that the TLB does not change behaviour
 */
public record MachineConfiguration(
    long ramSize, ClockMode clockMode, boolean tlbEnabled, Engine engine) {
  public static final long DEFAULT_RAM_SIZE = 256L << 20;

  private static final long SMALLEST_RAM = 1L << 20;
  private static final long LARGEST_RAM = 64L << 30;

  public MachineConfiguration {
    if (ramSize < SMALLEST_RAM || ramSize > LARGEST_RAM || ramSize % 4096 != 0) {
      throw new YmirConfigurationException(
          "RAM must be between 1 MiB and 64 GiB, in whole pages, but is " + ramSize + " bytes");
    }
  }

  public static MachineConfiguration deterministic() {
    return new MachineConfiguration(
        DEFAULT_RAM_SIZE, ClockMode.DETERMINISTIC, true, Engine.COMPILER);
  }

  public MachineConfiguration withRamSize(final long size) {
    return new MachineConfiguration(size, clockMode, tlbEnabled, engine);
  }

  public MachineConfiguration withClockMode(final ClockMode mode) {
    return new MachineConfiguration(ramSize, mode, tlbEnabled, engine);
  }

  public MachineConfiguration withTlb(final boolean enabled) {
    return new MachineConfiguration(ramSize, clockMode, enabled, engine);
  }

  public MachineConfiguration withEngine(final Engine newEngine) {
    return new MachineConfiguration(ramSize, clockMode, tlbEnabled, newEngine);
  }
}
