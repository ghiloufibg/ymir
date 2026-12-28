package io.github.ghiloufibg.ymir.mmu;

import io.github.ghiloufibg.ymir.core.StateTransfer;
import java.util.Arrays;

/**
 * Direct-mapped translation cache holding only 4 KiB pages of RAM that the access may use in full.
 * Superpages are cached one 4 KiB piece at a time.
 */
public final class Tlb {
  public static final long MISS = -1;

  private static final int INDEX_BITS = 8;
  private static final int INDEX_MASK = (1 << INDEX_BITS) - 1;
  private static final long INVALID = -1;

  private final long[] tags = new long[(Access.COUNT * Context.COUNT) << INDEX_BITS];
  private final long[] offsetDeltas = new long[tags.length];
  private final byte[] levels = new byte[tags.length];

  public Tlb() {
    flush();
  }

  void transfer(final StateTransfer state) {
    state.values(tags);
    state.values(offsetDeltas);
    state.values(levels);
  }

  /** Mixes in higher bits, or two busy pages 1 MiB apart would keep replacing each other. */
  private static int slot(final int access, final int context, final long page) {
    final int index = (int) (page ^ page >>> INDEX_BITS) & INDEX_MASK;
    return ((access * Context.COUNT + context) << INDEX_BITS) | index;
  }

  /**
   * Returns the offset in RAM, or {@link #MISS}, also when the access crosses into another page.
   */
  public long lookup(final int access, final int context, final long address, final int size) {
    final long page = address >>> 12;
    final int slot = slot(access, context, page);
    if (tags[slot] == page && (address & 0xFFF) <= 4096 - size) {
      return address + offsetDeltas[slot];
    }
    return MISS;
  }

  void insert(
      final int access,
      final int context,
      final long address,
      final long ramOffset,
      final int level) {
    final long page = address >>> 12;
    final int slot = slot(access, context, page);
    tags[slot] = page;
    offsetDeltas[slot] = ramOffset - address;
    levels[slot] = (byte) level;
  }

  public void flush() {
    Arrays.fill(tags, INVALID);
  }

  /** Drops every piece of whichever page, of any size, translated this address. */
  void flushAddress(final long address) {
    final long page = address >>> 12;
    for (int slot = 0; slot < tags.length; slot++) {
      if (((tags[slot] ^ page) >>> (9 * levels[slot])) == 0) {
        tags[slot] = INVALID;
      }
    }
  }
}
