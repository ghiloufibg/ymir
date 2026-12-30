package io.github.ghiloufibg.ymir.devices;

import io.github.ghiloufibg.ymir.core.Device;
import io.github.ghiloufibg.ymir.core.InterruptLine;
import io.github.ghiloufibg.ymir.core.StateTransfer;
import java.util.Arrays;
import java.util.List;
import java.util.function.LongSupplier;

/** The core-local interruptor: a software interrupt and a timer for each hart. */
public final class Clint implements Device {
  private static final long TIME_COMPARE = 0x4000;
  private static final long TIME = 0xBFF8;

  private final LongSupplier clock;
  private final List<InterruptLine> software;
  private final List<InterruptLine> timers;
  private final int[] softwarePending;
  private final long[] timeCompare;
  private long timeOffset;

  /** The lists have one line for each hart. */
  public Clint(
      final LongSupplier clock,
      final List<InterruptLine> software,
      final List<InterruptLine> timers) {
    this.clock = clock;
    this.software = List.copyOf(software);
    this.timers = List.copyOf(timers);
    this.softwarePending = new int[software.size()];
    this.timeCompare = new long[timers.size()];
    Arrays.fill(timeCompare, -1);
  }

  /** Saves or restores the registers. The harts keep the state of the wires. */
  public void transfer(final StateTransfer state) {
    state.values(softwarePending);
    state.values(timeCompare);
    timeOffset = state.value(timeOffset);
  }

  public long time() {
    return clock.getAsLong() + timeOffset;
  }

  /**
   * Updates the timer wires. The machine calls this as time passes. Returns the ticks until the
   * next timer that is not due yet, or {@link Long#MAX_VALUE} if there is none.
   */
  public long update() {
    final long now = time();
    long next = Long.MAX_VALUE;
    for (int hart = 0; hart < timeCompare.length; hart++) {
      final boolean due = Long.compareUnsigned(now, timeCompare[hart]) >= 0;
      timers.get(hart).set(due);
      final long remaining = timeCompare[hart] - now;
      if (!due && remaining >= 0) {
        next = Math.min(next, remaining);
      }
    }
    return next;
  }

  @Override
  public long read(final long offset, final int size) {
    final long register = offset & ~7L;
    final long value;
    if (register == TIME) {
      value = time();
    } else if (register >= TIME_COMPARE) {
      final long hart = (register - TIME_COMPARE) / 8;
      value = hart < timeCompare.length ? timeCompare[(int) hart] : 0;
    } else {
      final long hart = register / 4;
      value = software(hart) | software(hart + 1) << 32;
    }
    return RegisterAccess.extract(value, offset, size);
  }

  private long software(final long hart) {
    return hart < softwarePending.length ? softwarePending[(int) hart] : 0;
  }

  @Override
  public void write(final long offset, final int size, final long value) {
    final long register = offset & ~7L;
    if (register == TIME) {
      final long time = time();
      timeOffset += RegisterAccess.insert(time, offset, size, value) - time;
      update();
    } else if (register >= TIME_COMPARE) {
      final long hart = (register - TIME_COMPARE) / 8;
      if (hart < timeCompare.length) {
        timeCompare[(int) hart] =
            RegisterAccess.insert(timeCompare[(int) hart], offset, size, value);
        update();
      }
    } else if (offset % 4 == 0) {
      setSoftware(offset / 4, value);
      if (size == 8) {
        setSoftware(offset / 4 + 1, value >>> 32);
      }
    }
  }

  private void setSoftware(final long hart, final long value) {
    if (hart < softwarePending.length) {
      softwarePending[(int) hart] = (int) value & 1;
      software.get((int) hart).set((value & 1) != 0);
    }
  }
}
