package io.github.ghiloufibg.ymir.devices;

import io.github.ghiloufibg.ymir.core.Device;
import io.github.ghiloufibg.ymir.core.InterruptLine;
import io.github.ghiloufibg.ymir.core.StateTransfer;
import java.util.List;

/**
 * The platform-level interrupt controller (RISC-V PLIC specification), with 31 level-triggered
 * sources. Each context is one privilege level of one hart.
 */
public final class Plic implements Device {
  public static final int SOURCES = 31;

  private static final long PENDING = 0x1000;
  private static final long ENABLE = 0x2000;
  private static final long ENABLE_STRIDE = 0x80;
  private static final long CONTEXT = 0x20_0000;
  private static final long CONTEXT_STRIDE = 0x1000;
  private static final int CLAIM = 4;
  private static final int MAX_PRIORITY = 7;

  private final List<InterruptLine> outputs;
  private final int[] priorities = new int[SOURCES + 1];
  private final int[] enabled;
  private final int[] thresholds;

  /** The state of the device wires, one bit per source. */
  private int asserted;

  /** Sources claimed and not yet completed, whose gateway stays closed. */
  private int claimed;

  public Plic(final List<InterruptLine> outputs) {
    this.outputs = List.copyOf(outputs);
    this.enabled = new int[outputs.size()];
    this.thresholds = new int[outputs.size()];
  }

  /** Saves or restores the registers and the state of the wires. */
  public void transfer(final StateTransfer state) {
    state.values(priorities);
    state.values(enabled);
    state.values(thresholds);
    asserted = state.value(asserted);
    claimed = state.value(claimed);
  }

  /** The wire a device drives. */
  public InterruptLine source(final int number) {
    return on -> {
      asserted = on ? asserted | 1 << number : asserted & ~(1 << number);
      update();
    };
  }

  private int pending() {
    return asserted & ~claimed;
  }

  private void update() {
    for (int context = 0; context < enabled.length; context++) {
      outputs.get(context).set(bestSource(context, thresholds[context]) != 0);
    }
  }

  /** The pending source with the highest priority above the threshold, lowest number first. */
  private int bestSource(final int context, final int threshold) {
    int best = 0;
    int bestPriority = threshold;
    final int candidates = pending() & enabled[context];
    if (candidates == 0) {
      return 0;
    }
    for (int source = 1; source <= SOURCES; source++) {
      if ((candidates >>> source & 1) != 0 && priorities[source] > bestPriority) {
        best = source;
        bestPriority = priorities[source];
      }
    }
    return best;
  }

  @Override
  public long read(final long offset, final int size) {
    if (offset < PENDING) {
      final int source = (int) (offset / 4);
      return source <= SOURCES ? priorities[source] : 0;
    }
    if (offset < ENABLE) {
      return offset == PENDING ? Integer.toUnsignedLong(pending()) : 0;
    }
    if (offset < CONTEXT) {
      final int context = enableContext(offset);
      return context >= 0 ? Integer.toUnsignedLong(enabled[context]) : 0;
    }
    final int context = (int) ((offset - CONTEXT) / CONTEXT_STRIDE);
    if (context >= enabled.length) {
      return 0;
    }
    return switch ((int) (offset % CONTEXT_STRIDE)) {
      case 0 -> thresholds[context];
      case CLAIM -> claim(context);
      default -> 0;
    };
  }

  /** The context whose first enable word is at this offset, or -1. */
  private int enableContext(final long offset) {
    final long relative = offset - ENABLE;
    final long context = relative / ENABLE_STRIDE;
    return relative % ENABLE_STRIDE == 0 && context < enabled.length ? (int) context : -1;
  }

  /** The threshold masks the interrupt wire, not the claim. */
  private int claim(final int context) {
    final int source = bestSource(context, 0);
    claimed |= source == 0 ? 0 : 1 << source;
    update();
    return source;
  }

  @Override
  public void write(final long offset, final int size, final long value) {
    if (offset < PENDING) {
      final int source = (int) (offset / 4);
      if (source > 0 && source <= SOURCES) {
        priorities[source] = (int) value & MAX_PRIORITY;
      }
    } else if (offset >= ENABLE && offset < CONTEXT) {
      final int context = enableContext(offset);
      if (context >= 0) {
        enabled[context] = (int) value & ~1; // Source 0 does not exist.
      }
    } else if (offset >= CONTEXT) {
      writeContext(offset, (int) value);
    }
    update();
  }

  private void writeContext(final long offset, final int value) {
    final int context = (int) ((offset - CONTEXT) / CONTEXT_STRIDE);
    if (context >= enabled.length) {
      return;
    }
    final int register = (int) (offset % CONTEXT_STRIDE);
    if (register == 0) {
      thresholds[context] = value & MAX_PRIORITY;
    } else if (register == CLAIM && value > 0 && value <= SOURCES) {
      claimed &= ~(1 << value);
    }
  }
}
