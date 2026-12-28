package io.github.ghiloufibg.ymir.mmu;

import io.github.ghiloufibg.ymir.core.StateTransfer;
import io.github.ghiloufibg.ymir.memory.Ram;

/** Virtual to physical translation: TLB, page table walk and physical memory protection. */
public final class AddressTranslator {
  public static final long PAGE_FAULT = PageTableWalker.PAGE_FAULT;
  public static final long ACCESS_FAULT = PageTableWalker.ACCESS_FAULT;

  private static final int SV39 = 8;
  private static final long ROOT_PAGE_MASK = (1L << 44) - 1;
  private static final long PHYSICAL_ADDRESS_LIMIT = 1L << 56;

  private final Ram ram;
  private final PhysicalMemoryProtection protection = new PhysicalMemoryProtection();
  private final PageTableWalker walker;
  private final Tlb tlb = new Tlb();
  private final boolean tlbEnabled;
  private long satp;
  private boolean executableReadable;

  public AddressTranslator(final Ram ram, final boolean tlbEnabled) {
    this.ram = ram;
    this.walker = new PageTableWalker(ram, protection);
    this.tlbEnabled = tlbEnabled;
  }

  /**
   * Saves or restores the state, with the content of the TLB, because a guest that forgets an
   * SFENCE.VMA can tell the difference.
   */
  public void transfer(final StateTransfer state) {
    satp = state.value(satp);
    executableReadable = state.value(executableReadable);
    protection.transfer(state);
    tlb.transfer(state);
    if (!tlbEnabled) {
      tlb.flush();
    }
  }

  public Tlb tlb() {
    return tlb;
  }

  public PhysicalMemoryProtection protection() {
    return protection;
  }

  public long satp() {
    return satp;
  }

  /** Ignores unsupported modes, as the specification requires. No ASID bits are implemented. */
  public void setSatp(final long value) {
    final int mode = (int) (value >>> 60);
    if (mode == 0 || mode == SV39) {
      satp = ((long) mode << 60) | (value & ROOT_PAGE_MASK);
      tlb.flush();
    }
  }

  /** Mirrors {@code mstatus.MXR}. */
  public void setExecutableReadable(final boolean value) {
    if (executableReadable != value) {
      executableReadable = value;
      tlb.flush();
    }
  }

  /** Must be called after changing {@link #protection()}. */
  public void protectionChanged() {
    tlb.flush();
  }

  public void flushAddress(final long address) {
    tlb.flushAddress(address);
  }

  /**
   * Returns the physical address, {@link #PAGE_FAULT} or {@link #ACCESS_FAULT}. The access must not
   * cross a page boundary.
   */
  public long translate(final int access, final int context, final long address, final int size) {
    final long cached = tlb.lookup(access, context, address, size);
    if (cached != Tlb.MISS) {
      return ram.base() + cached;
    }
    final boolean paged = context != Context.MACHINE && satp >>> 60 == SV39;
    final long physical =
        paged
            ? walker.walk(satp & ROOT_PAGE_MASK, address, access, context, executableReadable)
            : bare(address);
    if (physical < 0) {
      return physical;
    }
    final boolean machine = context == Context.MACHINE;
    if (!protection.permits(physical, size, access, machine)) {
      return ACCESS_FAULT;
    }
    final long page = physical & ~0xFFFL;
    if (tlbEnabled && ram.contains(page, 4096) && protection.isUniform(page)) {
      tlb.insert(access, context, address, physical - ram.base(), paged ? walker.leafLevel() : 0);
    }
    return physical;
  }

  /** Translates a read for a debugger: no permission check beyond the page's, and no TLB change. */
  public long peek(final int context, final long address) {
    final boolean paged = context != Context.MACHINE && satp >>> 60 == SV39;
    if (!paged) {
      return bare(address);
    }
    return walker.walk(
        satp & ROOT_PAGE_MASK, address, Access.READ, Context.SUPERVISOR_USER_ACCESS, true);
  }

  private static long bare(final long address) {
    return Long.compareUnsigned(address, PHYSICAL_ADDRESS_LIMIT) < 0 ? address : ACCESS_FAULT;
  }
}
