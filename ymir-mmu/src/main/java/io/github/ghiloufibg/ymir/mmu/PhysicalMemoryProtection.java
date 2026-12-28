package io.github.ghiloufibg.ymir.mmu;

import io.github.ghiloufibg.ymir.core.StateTransfer;

/** PMP with 16 entries and 4-byte granularity (privileged specification, section 3.7). */
public final class PhysicalMemoryProtection {
  public static final int ENTRIES = 16;

  private static final int LOCKED = 0x80;
  private static final int MATCHING_SHIFT = 3;
  private static final int OFF = 0;
  private static final int TOP_OF_RANGE = 1;
  private static final int NATURALLY_ALIGNED_4 = 2;
  private static final long ADDRESS_MASK = (1L << 54) - 1;

  /** The permission bit of cfg that each {@link Access} needs: R, W, X. */
  private static final int[] PERMISSION = {1, 2, 4};

  private final int[] configurations = new int[ENTRIES];
  private final long[] addresses = new long[ENTRIES];

  void transfer(final StateTransfer state) {
    state.values(configurations);
    state.values(addresses);
  }

  public int configuration(final int entry) {
    return configurations[entry];
  }

  public long address(final int entry) {
    return addresses[entry];
  }

  public void setConfiguration(final int entry, final int value) {
    final boolean reserved = (value & 3) == 2; // Writable but not readable.
    if ((configurations[entry] & LOCKED) == 0 && !reserved) {
      configurations[entry] = value & 0x9F;
    }
  }

  public void setAddress(final int entry, final long value) {
    final boolean isLockedRangeStart =
        entry + 1 < ENTRIES
            && (configurations[entry + 1] & LOCKED) != 0
            && matching(entry + 1) == TOP_OF_RANGE;
    if ((configurations[entry] & LOCKED) == 0 && !isLockedRangeStart) {
      addresses[entry] = value & ADDRESS_MASK;
    }
  }

  private int matching(final int entry) {
    return (configurations[entry] >> MATCHING_SHIFT) & 3;
  }

  /** The first matching entry decides, and it must cover the whole access. */
  public boolean permits(
      final long address, final int size, final int access, final boolean machine) {
    for (int entry = 0; entry < ENTRIES; entry++) {
      final int matching = matching(entry);
      if (matching == OFF) {
        continue;
      }
      final long start = start(entry, matching);
      final long end = end(entry, matching);
      if (address < end && address + size > start) {
        if (address < start || address + size > end) {
          return false;
        }
        final boolean bypassed = machine && (configurations[entry] & LOCKED) == 0;
        return bypassed || (configurations[entry] & PERMISSION[access]) != 0;
      }
    }
    return machine;
  }

  /** Whether one entry, or none, decides for the whole page, so that the TLB may cache it. */
  boolean isUniform(final long pageAddress) {
    for (int entry = 0; entry < ENTRIES; entry++) {
      final int matching = matching(entry);
      if (matching == OFF) {
        continue;
      }
      final long start = start(entry, matching);
      final long end = end(entry, matching);
      if (pageAddress < end && pageAddress + 4096 > start) {
        return pageAddress >= start && pageAddress + 4096 <= end;
      }
    }
    return true;
  }

  private long start(final int entry, final int matching) {
    return switch (matching) {
      case TOP_OF_RANGE -> entry == 0 ? 0 : addresses[entry - 1] << 2;
      case NATURALLY_ALIGNED_4 -> addresses[entry] << 2;
      default -> (addresses[entry] & (addresses[entry] + 1)) << 2;
    };
  }

  private long end(final int entry, final int matching) {
    return switch (matching) {
      case TOP_OF_RANGE -> addresses[entry] << 2;
      case NATURALLY_ALIGNED_4 -> (addresses[entry] << 2) + 4;
      default -> ((addresses[entry] | (addresses[entry] + 1)) + 1) << 2;
    };
  }
}
