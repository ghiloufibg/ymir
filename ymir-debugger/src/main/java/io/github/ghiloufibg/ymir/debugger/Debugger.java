package io.github.ghiloufibg.ymir.debugger;

import io.github.ghiloufibg.ymir.core.PhysicalMemory;
import io.github.ghiloufibg.ymir.cpu.Hart;
import io.github.ghiloufibg.ymir.machine.Machine;
import io.github.ghiloufibg.ymir.machine.StopReason;
import java.util.Arrays;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;

/**
 * Controls a machine from outside. Nothing here changes what the guest does: the machine executes
 * the same instructions with or without a debugger.
 */
public final class Debugger {
  /** Why {@link #resume} returned. An empty reason means a breakpoint. */
  public record Stop(long pc, Optional<StopReason> reason) {
    public boolean atBreakpoint() {
      return reason.isEmpty();
    }
  }

  private final Machine machine;
  private long[] breakpoints = {};

  /** Null for the one that executes. */
  private Hart selected;

  public Debugger(final Machine machine) {
    this.machine = machine;
  }

  /** The hart to look at: the one that executed last, unless another one is selected. */
  public Hart hart() {
    return selected == null ? machine.hart() : selected;
  }

  /** Looks at another hart, until any of them goes on. */
  public void select(final Hart hart) {
    selected = hart;
  }

  /** Adds a breakpoint at a virtual address. */
  public void addBreakpoint(final long address) {
    if (!isBreakpoint(address)) {
      breakpoints = Arrays.copyOf(breakpoints, breakpoints.length + 1);
      breakpoints[breakpoints.length - 1] = address;
    }
  }

  /** Returns whether there was one. */
  public boolean removeBreakpoint(final long address) {
    final long[] remaining = Arrays.stream(breakpoints).filter(b -> b != address).toArray();
    final boolean found = remaining.length != breakpoints.length;
    breakpoints = remaining;
    return found;
  }

  public long[] breakpoints() {
    return breakpoints.clone();
  }

  private boolean isBreakpoint(final long address) {
    for (final long breakpoint : breakpoints) {
      if (breakpoint == address) {
        return true;
      }
    }
    return false;
  }

  /** Executes one instruction. */
  public Optional<StopReason> step() {
    selected = null;
    return machine.step();
  }

  /** Runs to the next breakpoint, leaving the current one, or for this many cycles. */
  public Stop resume(final long maxCycles) {
    if (breakpoints.length == 0) {
      selected = null;
      final StopReason reason = machine.run(maxCycles);
      return new Stop(hart().pc(), Optional.of(reason));
    }
    final long start = machine.cycles();
    do {
      final Optional<StopReason> reason = step();
      if (reason.isPresent()) {
        return new Stop(hart().pc(), reason);
      }
      if (machine.cycles() - start >= maxCycles) {
        return new Stop(hart().pc(), Optional.of(StopReason.CYCLE_LIMIT));
      }
    } while (hart().isWaiting() || !isBreakpoint(hart().pc()));
    return new Stop(hart().pc(), Optional.empty());
  }

  /** Translates as the hart would now. Empty if the address is not mapped. */
  public OptionalLong physicalAddress(final long address) {
    final Hart hart = hart();
    final long physical = hart.translator().peek(hart.control().fetchContext(), address);
    return physical < 0 ? OptionalLong.empty() : OptionalLong.of(physical);
  }

  /**
   * One byte of virtual memory, or empty if it is not mapped to RAM. Devices are never read, since
   * that could change them.
   */
  public OptionalInt readByte(final long address) {
    final OptionalLong physical = physicalAddress(address);
    return physical.isPresent() ? readPhysicalByte(physical.getAsLong()) : OptionalInt.empty();
  }

  public OptionalInt readPhysicalByte(final long address) {
    final PhysicalMemory ram = machine.ram();
    return ram.contains(address, 1)
        ? OptionalInt.of((int) ram.read(address, 1))
        : OptionalInt.empty();
  }

  /** The bits of the instruction at a virtual address, whose length the low bits tell. */
  public OptionalInt readInstruction(final long address) {
    int raw = 0;
    for (int i = 0; i < 4; i++) {
      final OptionalInt value = readByte(address + i);
      if (value.isEmpty()) {
        final boolean shortOne = i >= 2 && (raw & 3) != 3;
        return shortOne ? OptionalInt.of(raw) : OptionalInt.empty();
      }
      raw |= value.getAsInt() << (8 * i);
    }
    return OptionalInt.of(raw);
  }
}
