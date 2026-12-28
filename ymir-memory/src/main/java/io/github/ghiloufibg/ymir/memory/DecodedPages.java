package io.github.ghiloufibg.ymir.memory;

/**
 * Decoded instructions attached to pages of RAM, one slot per 2 bytes, zero meaning not decoded
 * yet. Any write to a page drops its instructions, so they can never be stale.
 */
public final class DecodedPages {
  private static final int SLOTS = 2048;

  private final long[][] pages;

  DecodedPages(final long ramSize) {
    pages = new long[(int) (ramSize >>> 12)][];
  }

  /** The instructions of the page at this offset in RAM, created if needed. */
  public long[] page(final long ramOffset) {
    final int page = (int) (ramOffset >>> 12);
    if (pages[page] == null) {
      pages[page] = new long[SLOTS];
    }
    return pages[page];
  }

  public boolean isDecoded(final long ramOffset) {
    return pages[(int) (ramOffset >>> 12)] != null;
  }

  /** Must be called for every write to RAM that does not go through {@link Ram}. */
  public void written(final long ramOffset, final long length) {
    final int last = (int) (ramOffset + length - 1 >>> 12);
    for (int page = (int) (ramOffset >>> 12); page <= last; page++) {
      pages[page] = null;
    }
  }
}
