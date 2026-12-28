package io.github.ghiloufibg.ymir.machine;

import io.github.ghiloufibg.ymir.core.MemoryMap;
import io.github.ghiloufibg.ymir.core.StateTransfer;
import java.util.concurrent.locks.LockSupport;
import java.util.function.LongSupplier;

/** The source of {@code mtime}, in ticks of 100 ns. */
interface Clock {
  long NANOS_PER_TICK = 1_000_000_000L / MemoryMap.TIMEBASE_FREQUENCY;

  long time();

  /** How many cycles the hart may run before this many ticks have passed. */
  long cyclesFor(long ticks);

  /** Lets time pass while the hart waits for an interrupt. */
  void idle(long ticks);

  /** Saves the time, or continues from the saved time. */
  void transfer(StateTransfer state);

  static Clock of(final ClockMode mode, final LongSupplier cycles) {
    return switch (mode) {
      case DETERMINISTIC -> new Deterministic(cycles);
      case REAL_TIME -> new RealTime();
    };
  }

  /** Time is the cycle count, plus the idle time skipped. */
  final class Deterministic implements Clock {
    private static final long CYCLES_PER_TICK = 10;

    private final LongSupplier cycles;
    private long skippedCycles;

    Deterministic(final LongSupplier cycles) {
      this.cycles = cycles;
    }

    @Override
    public void transfer(final StateTransfer state) {
      skippedCycles = state.value(skippedCycles);
    }

    @Override
    public long time() {
      return (cycles.getAsLong() + skippedCycles) / CYCLES_PER_TICK;
    }

    @Override
    public long cyclesFor(final long ticks) {
      final long elapsed = (cycles.getAsLong() + skippedCycles) % CYCLES_PER_TICK;
      return ticks > Long.MAX_VALUE / CYCLES_PER_TICK
          ? Long.MAX_VALUE
          : ticks * CYCLES_PER_TICK - elapsed;
    }

    @Override
    public void idle(final long ticks) {
      skippedCycles += cyclesFor(ticks);
    }
  }

  /** Time is the host's. */
  final class RealTime implements Clock {
    private static final long LONGEST_SLEEP_NANOS = 1_000_000_000L;

    private long start = System.nanoTime();

    @Override
    public void transfer(final StateTransfer state) {
      final long time = state.value(time());
      start = System.nanoTime() - time * NANOS_PER_TICK;
    }

    @Override
    public long time() {
      return (System.nanoTime() - start) / NANOS_PER_TICK;
    }

    @Override
    public long cyclesFor(final long ticks) {
      return Long.MAX_VALUE;
    }

    /** Input unparks the thread early. */
    @Override
    public void idle(final long ticks) {
      final long longestTicks = LONGEST_SLEEP_NANOS / NANOS_PER_TICK;
      LockSupport.parkNanos(this, Math.min(ticks, longestTicks) * NANOS_PER_TICK);
    }
  }
}
