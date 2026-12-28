package io.github.ghiloufibg.ymir.mmu;

import io.github.ghiloufibg.ymir.memory.Ram;

/** The Sv39 page table walk (privileged specification, sections 4.3.2 and 4.4). */
final class PageTableWalker {
  static final long PAGE_FAULT = -1;
  static final long ACCESS_FAULT = -2;

  private static final int LEVELS = 3;
  private static final long VALID = 1;
  private static final long READ = 1 << 1;
  private static final long WRITE = 1 << 2;
  private static final long EXECUTE = 1 << 3;
  private static final long USER = 1 << 4;
  private static final long ACCESSED = 1 << 6;
  private static final long DIRTY = 1 << 7;
  private static final long PHYSICAL_PAGE_MASK = (1L << 44) - 1;

  /** Bits 63 to 54 belong to extensions Ymir does not have, and must be zero. */
  private static final int RESERVED_SHIFT = 54;

  private final Ram ram;
  private final PhysicalMemoryProtection protection;
  private int leafLevel;

  PageTableWalker(final Ram ram, final PhysicalMemoryProtection protection) {
    this.ram = ram;
    this.protection = protection;
  }

  /** The level of the last leaf found: 0 for 4 KiB, 1 for 2 MiB, 2 for 1 GiB. */
  int leafLevel() {
    return leafLevel;
  }

  /** Returns the physical address, {@link #PAGE_FAULT} or {@link #ACCESS_FAULT}. */
  long walk(
      final long rootPage,
      final long address,
      final int access,
      final int context,
      final boolean executableReadable) {
    final boolean canonical = (address << 25) >> 25 == address;
    if (!canonical) {
      return PAGE_FAULT;
    }
    long table = rootPage << 12;
    for (int level = LEVELS - 1; level >= 0; level--) {
      final long index = (address >>> (12 + 9 * level)) & 0x1FF;
      final long entryAddress = table + index * 8;
      if (!ram.contains(entryAddress, 8)
          || !protection.permits(entryAddress, 8, Access.READ, false)) {
        return ACCESS_FAULT;
      }
      final long entry = ram.read(entryAddress, 8);
      final boolean writeOnly = (entry & (READ | WRITE)) == WRITE;
      if ((entry & VALID) == 0 || writeOnly || entry >>> RESERVED_SHIFT != 0) {
        return PAGE_FAULT;
      }
      final long physicalPage = (entry >>> 10) & PHYSICAL_PAGE_MASK;
      if ((entry & (READ | WRITE | EXECUTE)) != 0) {
        leafLevel = level;
        return leaf(entry, physicalPage, level, address, access, context, executableReadable);
      }
      final boolean reservedInPointer = (entry & (USER | ACCESSED | DIRTY)) != 0;
      if (reservedInPointer) {
        return PAGE_FAULT;
      }
      table = physicalPage << 12;
    }
    return PAGE_FAULT;
  }

  private static long leaf(
      final long entry,
      final long physicalPage,
      final int level,
      final long address,
      final int access,
      final int context,
      final boolean executableReadable) {
    final long pagesMask = (1L << (9 * level)) - 1;
    final boolean misalignedSuperpage = (physicalPage & pagesMask) != 0;
    if (misalignedSuperpage || !permits(entry, access, context, executableReadable)) {
      return PAGE_FAULT;
    }
    // The Svade behaviour: software, not the walk, sets the accessed and dirty bits.
    final long needed = access == Access.WRITE ? ACCESSED | DIRTY : ACCESSED;
    if ((entry & needed) != needed) {
      return PAGE_FAULT;
    }
    final long offsetMask = (1L << (12 + 9 * level)) - 1;
    return (physicalPage << 12) | (address & offsetMask);
  }

  private static boolean permits(
      final long entry, final int access, final int context, final boolean executableReadable) {
    final boolean userPage = (entry & USER) != 0;
    final boolean modeAllowed =
        switch (context) {
          case Context.USER -> userPage;
          case Context.SUPERVISOR -> !userPage;
          // SUM lets the supervisor read and write user pages, never execute them.
          default -> !userPage || access != Access.EXECUTE;
        };
    final long permission =
        switch (access) {
          case Access.READ -> executableReadable ? READ | EXECUTE : READ;
          case Access.WRITE -> WRITE;
          default -> EXECUTE;
        };
    return modeAllowed && (entry & permission) != 0;
  }
}
