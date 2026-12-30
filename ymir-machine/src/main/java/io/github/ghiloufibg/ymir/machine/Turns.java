package io.github.ghiloufibg.ymir.machine;

import io.github.ghiloufibg.ymir.core.StateTransfer;
import io.github.ghiloufibg.ymir.cpu.Hart;
import java.util.List;

/**
 * Decides which hart runs. They take turns, so that a run can be repeated exactly. Who runs when
 * depends only on what the guest does, and never on how the machine is run: in one go, step by
 * step, or by another engine.
 */
final class Turns {
  /** Long enough to make changing cheap, and short enough that harts seldom wait long. */
  private static final long CYCLES = 10_000;

  private final List<Hart> harts;
  private int current;

  /** In cycles of all harts. */
  private long end = CYCLES;

  Turns(final List<Hart> harts) {
    this.harts = List.copyOf(harts);
  }

  void transfer(final StateTransfer state) {
    current = state.value(current);
    end = state.value(end);
  }

  List<Hart> harts() {
    return harts;
  }

  Hart current() {
    return harts.get(current);
  }

  /** What all harts have executed together. */
  long cycles() {
    long sum = 0;
    for (int i = 0; i < harts.size(); i++) {
      sum += harts.get(i).control().cycles();
    }
    return sum;
  }

  /** How many cycles the current hart may still run. */
  long remaining() {
    return harts.size() == 1 ? Long.MAX_VALUE : end - cycles();
  }

  /** Lets the others run, because the current hart waits for one of them. */
  void end() {
    end = cycles();
  }

  /** Changes to the next hart that is not asleep, if the turn is over. */
  void update() {
    if (harts.size() == 1 || !current().isWaiting() && cycles() < end) {
      return;
    }
    for (int i = 1; i <= harts.size(); i++) {
      final int next = (current + i) % harts.size();
      if (!harts.get(next).isWaiting()) {
        if (next != current) {
          current().cancelReservation();
          current = next;
        }
        end = cycles() + CYCLES;
        return;
      }
    }
  }
}
