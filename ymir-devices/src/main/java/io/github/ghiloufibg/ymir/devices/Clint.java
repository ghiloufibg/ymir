package io.github.ghiloufibg.ymir.devices;

import io.github.ghiloufibg.ymir.core.Device;
import io.github.ghiloufibg.ymir.core.InterruptLine;
import io.github.ghiloufibg.ymir.core.StateTransfer;
import java.util.function.LongSupplier;

/** The core-local interruptor: software interrupt, timer and time comparison of one hart. */
public final class Clint implements Device {
  private static final long SOFTWARE_INTERRUPT = 0;
  private static final long TIME_COMPARE = 0x4000;
  private static final long TIME = 0xBFF8;

  private final LongSupplier clock;
  private final InterruptLine software;
  private final InterruptLine timer;
  private boolean softwarePending;
  private long timeCompare = -1;
  private long timeOffset;

  public Clint(final LongSupplier clock, final InterruptLine software, final InterruptLine timer) {
    this.clock = clock;
    this.software = software;
    this.timer = timer;
  }

  /** Saves or restores the registers. The hart keeps the state of the wires. */
  public void transfer(final StateTransfer state) {
    softwarePending = state.value(softwarePending);
    timeCompare = state.value(timeCompare);
    timeOffset = state.value(timeOffset);
  }

  public long time() {
    return clock.getAsLong() + timeOffset;
  }

  /** Ticks until the timer interrupt, 0 if it is due, or {@link Long#MAX_VALUE} for never. */
  public long ticksUntilTimer() {
    final long now = time();
    if (Long.compareUnsigned(now, timeCompare) >= 0) {
      return 0;
    }
    final long remaining = timeCompare - now;
    return remaining < 0 ? Long.MAX_VALUE : remaining;
  }

  /** Updates the timer wire. The machine calls this as time passes. */
  public void update() {
    timer.set(ticksUntilTimer() == 0);
  }

  @Override
  public long read(final long offset, final int size) {
    final long register = offset & ~7L;
    final long value;
    if (register == SOFTWARE_INTERRUPT) {
      value = softwarePending ? 1 : 0;
    } else if (register == TIME_COMPARE) {
      value = timeCompare;
    } else if (register == TIME) {
      value = time();
    } else {
      value = 0;
    }
    return RegisterAccess.extract(value, offset, size);
  }

  @Override
  public void write(final long offset, final int size, final long value) {
    final long register = offset & ~7L;
    if (register == SOFTWARE_INTERRUPT && (offset & 4) == 0) {
      softwarePending = (value & 1) != 0;
      software.set(softwarePending);
    } else if (register == TIME_COMPARE) {
      timeCompare = RegisterAccess.insert(timeCompare, offset, size, value);
      update();
    } else if (register == TIME) {
      final long time = time();
      timeOffset += RegisterAccess.insert(time, offset, size, value) - time;
      update();
    }
  }
}
