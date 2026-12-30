package io.github.ghiloufibg.ymir.cpu;

import io.github.ghiloufibg.ymir.core.StateTransfer;
import io.github.ghiloufibg.ymir.mmu.AddressTranslator;
import io.github.ghiloufibg.ymir.mmu.Context;
import io.github.ghiloufibg.ymir.mmu.PhysicalMemoryProtection;
import java.util.function.LongSupplier;

/**
 * The control registers, the privilege level, and trap entry and return (privileged specification,
 * chapters 3 and 4). Checking that a register exists and may be accessed is separate from reading
 * and writing it, so that an illegal access can become a trap.
 */
public final class ControlRegisters {
  private static final long SIE_BIT = 1L << 1;
  private static final long MIE_BIT = 1L << 3;
  private static final long SPIE = 1L << 5;
  private static final long MPIE = 1L << 7;
  private static final long SPP = 1L << 8;
  private static final int MPP_SHIFT = 11;
  private static final long MPP = 3L << MPP_SHIFT;

  /**
   * The floating-point state (section 3.1.6.6). Off makes every use of it illegal, and dirty tells
   * the operating system to save the registers.
   */
  private static final long FS = 3L << 13;

  private static final long STATE_DIRTY = 1L << 63;
  private static final long MPRV = 1L << 17;
  private static final long SUM = 1L << 18;
  private static final long MXR = 1L << 19;
  private static final long TVM = 1L << 20;
  private static final long TW = 1L << 21;
  private static final long TSR = 1L << 22;
  private static final long MODES_64_BIT = 2L << 32 | 2L << 34;

  private static final long MSTATUS_WRITABLE =
      SIE_BIT | MIE_BIT | SPIE | MPIE | SPP | MPP | FS | MPRV | SUM | MXR | TVM | TW | TSR;
  private static final long SSTATUS_WRITABLE = SIE_BIT | SPIE | SPP | FS | SUM | MXR;
  private static final long SSTATUS_VISIBLE = SSTATUS_WRITABLE | 2L << 32 | STATE_DIRTY;

  private static final long MISA_VALUE =
      2L << 62
          | extension('A')
          | extension('C')
          | extension('D')
          | extension('F')
          | extension('I')
          | extension('M')
          | extension('S')
          | extension('U');

  private static final long SUPERVISOR_INTERRUPTS =
      1L << Trap.SUPERVISOR_SOFTWARE | 1L << Trap.SUPERVISOR_TIMER | 1L << Trap.SUPERVISOR_EXTERNAL;
  private static final long MACHINE_INTERRUPTS =
      1L << Trap.MACHINE_SOFTWARE | 1L << Trap.MACHINE_TIMER | 1L << Trap.MACHINE_EXTERNAL;

  /** Every exception except a call from machine mode, which cannot come from a lower level. */
  private static final long DELEGATABLE_EXCEPTIONS = 0xB3FF;

  private static final long INTERRUPT = 1L << 63;
  private static final int VECTORED = 1;

  /** Highest priority first (section 3.1.9). */
  private static final int[] INTERRUPT_PRIORITY = {
    Trap.MACHINE_EXTERNAL,
    Trap.MACHINE_SOFTWARE,
    Trap.MACHINE_TIMER,
    Trap.SUPERVISOR_EXTERNAL,
    Trap.SUPERVISOR_SOFTWARE,
    Trap.SUPERVISOR_TIMER
  };

  private final int hartId;
  private final AddressTranslator translator;
  private final LongSupplier time;

  private final SoftFloat arithmetic = new SoftFloat();

  private int privilege = Privilege.MACHINE;
  private long mstatus = MODES_64_BIT;
  private long medeleg;
  private long mideleg;
  private long mie;
  private long writtenPending;
  private long wiredPending;
  private long mtvec;
  private long mcounteren;
  private long mscratch;
  private long mepc;
  private long mcause;
  private long mtval;
  private long menvcfg;
  private long mcountinhibit;
  private long stvec;
  private long scounteren;
  private long sscratch;
  private long sepc;
  private long scause;
  private long stval;
  private long senvcfg;
  private long cycles;
  private long cycleOffset;
  private long retired;
  private long retiredOffset;
  private int roundingMode;

  ControlRegisters(final int hartId, final AddressTranslator translator, final LongSupplier time) {
    this.hartId = hartId;
    this.translator = translator;
    this.time = time;
  }

  void transfer(final StateTransfer state) {
    privilege = state.value(privilege);
    mstatus = state.value(mstatus);
    medeleg = state.value(medeleg);
    mideleg = state.value(mideleg);
    mie = state.value(mie);
    writtenPending = state.value(writtenPending);
    wiredPending = state.value(wiredPending);
    mtvec = state.value(mtvec);
    mcounteren = state.value(mcounteren);
    mscratch = state.value(mscratch);
    mepc = state.value(mepc);
    mcause = state.value(mcause);
    mtval = state.value(mtval);
    menvcfg = state.value(menvcfg);
    mcountinhibit = state.value(mcountinhibit);
    stvec = state.value(stvec);
    scounteren = state.value(scounteren);
    sscratch = state.value(sscratch);
    sepc = state.value(sepc);
    scause = state.value(scause);
    stval = state.value(stval);
    senvcfg = state.value(senvcfg);
    cycles = state.value(cycles);
    cycleOffset = state.value(cycleOffset);
    retired = state.value(retired);
    retiredOffset = state.value(retiredOffset);
    roundingMode = state.value(roundingMode);
    arithmetic.transfer(state);
  }

  private static long extension(final char letter) {
    return 1L << (letter - 'A');
  }

  public int privilege() {
    return privilege;
  }

  /** Everything executed so far, including instructions that trapped. Never written by guests. */
  public long cycles() {
    return cycles;
  }

  long retired() {
    return retired;
  }

  void setCounters(final long newCycles, final long newRetired) {
    cycles = newCycles;
    retired = newRetired;
  }

  /** The arithmetic unit, which holds the fflags register. */
  SoftFloat arithmetic() {
    return arithmetic;
  }

  /** The frm register, which can hold an invalid mode. */
  int roundingMode() {
    return roundingMode;
  }

  boolean isFloatingPointOn() {
    return (mstatus & FS) != 0;
  }

  void markFloatingPointDirty() {
    mstatus |= FS | STATE_DIRTY;
  }

  /** Sets or clears a pending bit driven by a device. */
  public void setWired(final int interrupt, final boolean asserted) {
    final long bit = 1L << interrupt;
    wiredPending = asserted ? wiredPending | bit : wiredPending & ~bit;
  }

  private long pending() {
    return writtenPending | wiredPending;
  }

  /** What WFI waits for: a pending, enabled interrupt, even when globally masked. */
  public boolean hasPendingInterrupt() {
    return (pending() & mie) != 0;
  }

  /** The interrupt to take now, or {@link Trap#NONE}. */
  int interruptToTake() {
    final long candidates = pending() & mie;
    if (candidates == 0) {
      return Trap.NONE;
    }
    final boolean machineEnabled = privilege != Privilege.MACHINE || (mstatus & MIE_BIT) != 0;
    final boolean supervisorEnabled =
        privilege == Privilege.USER
            || (privilege == Privilege.SUPERVISOR && (mstatus & SIE_BIT) != 0);
    long enabled = machineEnabled ? candidates & ~mideleg : 0;
    if (enabled == 0 && supervisorEnabled) {
      enabled = candidates & mideleg;
    }
    if (enabled == 0) {
      return Trap.NONE;
    }
    for (final int interrupt : INTERRUPT_PRIORITY) {
      if ((enabled >>> interrupt & 1) != 0) {
        return interrupt;
      }
    }
    return Trap.NONE;
  }

  /** Enters the trap handler and returns its address. */
  long enterTrap(final int cause, final boolean interrupt, final long pc, final long value) {
    final long delegation = interrupt ? mideleg : medeleg;
    final long causeValue = interrupt ? INTERRUPT | cause : cause;
    final boolean toSupervisor = privilege != Privilege.MACHINE && (delegation >>> cause & 1) != 0;
    final long vector;
    if (toSupervisor) {
      sepc = pc;
      scause = causeValue;
      stval = value;
      final long previousEnable = (mstatus & SIE_BIT) << 4;
      final long previousPrivilege = privilege == Privilege.SUPERVISOR ? SPP : 0;
      mstatus = mstatus & ~(SPP | SPIE | SIE_BIT) | previousPrivilege | previousEnable;
      privilege = Privilege.SUPERVISOR;
      vector = stvec;
    } else {
      mepc = pc;
      mcause = causeValue;
      mtval = value;
      final long previousEnable = (mstatus & MIE_BIT) << 4;
      mstatus = mstatus & ~(MPP | MPIE | MIE_BIT) | (long) privilege << MPP_SHIFT | previousEnable;
      privilege = Privilege.MACHINE;
      vector = mtvec;
    }
    final long base = vector & ~3L;
    return interrupt && (vector & 3) == VECTORED ? base + 4L * cause : base;
  }

  /** MRET. Returns the address to continue at. */
  long returnFromMachine() {
    privilege = (int) (mstatus >>> MPP_SHIFT & 3);
    final long enable = (mstatus & MPIE) >>> 4;
    mstatus = mstatus & ~(MPP | MIE_BIT) | MPIE | enable;
    leaveMachineMode();
    return mepc;
  }

  /** SRET. Returns the address to continue at. */
  long returnFromSupervisor() {
    privilege = (mstatus & SPP) != 0 ? Privilege.SUPERVISOR : Privilege.USER;
    final long enable = (mstatus & SPIE) >>> 4;
    mstatus = mstatus & ~(SPP | SIE_BIT) | SPIE | enable;
    leaveMachineMode();
    return sepc;
  }

  private void leaveMachineMode() {
    if (privilege != Privilege.MACHINE) {
      mstatus &= ~MPRV;
    }
  }

  boolean allowsMret() {
    return privilege == Privilege.MACHINE;
  }

  boolean allowsSret() {
    return privilege == Privilege.MACHINE
        || (privilege == Privilege.SUPERVISOR && (mstatus & TSR) == 0);
  }

  boolean allowsWfi() {
    return privilege == Privilege.MACHINE
        || (privilege == Privilege.SUPERVISOR && (mstatus & TW) == 0);
  }

  boolean allowsSfence() {
    return privilege == Privilege.MACHINE
        || (privilege == Privilege.SUPERVISOR && (mstatus & TVM) == 0);
  }

  /** The TLB {@link Context} of instruction fetches. */
  public int fetchContext() {
    return context(privilege, false);
  }

  /** The TLB {@link Context} of loads and stores, which MPRV and SUM can change. */
  int dataContext() {
    final int effective =
        privilege == Privilege.MACHINE && (mstatus & MPRV) != 0
            ? (int) (mstatus >>> MPP_SHIFT & 3)
            : privilege;
    return context(effective, (mstatus & SUM) != 0);
  }

  private static int context(final int privilege, final boolean userAccess) {
    return switch (privilege) {
      case Privilege.USER -> Context.USER;
      case Privilege.SUPERVISOR -> userAccess ? Context.SUPERVISOR_USER_ACCESS : Context.SUPERVISOR;
      default -> Context.MACHINE;
    };
  }

  /** Whether the register exists and the current privilege level may access it this way. */
  boolean isAccessible(final int number, final boolean write) {
    final boolean readOnly = number >>> 10 == 3;
    if (privilege < (number >>> 8 & 3) || (write && readOnly) || !exists(number)) {
      return false;
    }
    if (number == Csr.SATP) {
      return allowsSfence();
    }
    if (number <= Csr.FCSR) {
      return isFloatingPointOn();
    }
    return number < Csr.CYCLE || number > Csr.HPMCOUNTER31 || isCounterEnabled(number - Csr.CYCLE);
  }

  private boolean isCounterEnabled(final int counter) {
    return switch (privilege) {
      case Privilege.MACHINE -> true;
      case Privilege.SUPERVISOR -> (mcounteren >>> counter & 1) != 0;
      default -> (mcounteren & scounteren) >>> counter << 63 != 0;
    };
  }

  private static boolean exists(final int number) {
    return switch (number) {
      case Csr.FFLAGS,
          Csr.FRM,
          Csr.FCSR,
          Csr.SSTATUS,
          Csr.SIE,
          Csr.STVEC,
          Csr.SCOUNTEREN,
          Csr.SENVCFG,
          Csr.SSCRATCH,
          Csr.SEPC,
          Csr.SCAUSE,
          Csr.STVAL,
          Csr.SIP,
          Csr.SATP,
          Csr.MSTATUS,
          Csr.MISA,
          Csr.MEDELEG,
          Csr.MIDELEG,
          Csr.MIE,
          Csr.MTVEC,
          Csr.MCOUNTEREN,
          Csr.MENVCFG,
          Csr.MCOUNTINHIBIT,
          Csr.MSCRATCH,
          Csr.MEPC,
          Csr.MCAUSE,
          Csr.MTVAL,
          Csr.MIP,
          Csr.MCYCLE,
          Csr.MINSTRET,
          Csr.MVENDORID,
          Csr.MARCHID,
          Csr.MIMPID,
          Csr.MHARTID,
          Csr.MCONFIGPTR ->
          true;
      default ->
          isPmpConfiguration(number)
              || (number >= Csr.PMPADDR0 && number <= Csr.PMPADDR63)
              || (number >= Csr.MHPMEVENT3 && number <= Csr.MHPMEVENT31)
              || (number >= Csr.MHPMCOUNTER3 && number <= Csr.MHPMCOUNTER31)
              || (number >= Csr.CYCLE && number <= Csr.HPMCOUNTER31)
              || (number >= Csr.TSELECT && number <= Csr.TDATA3);
    };
  }

  /** On a 64-bit hart only the even-numbered configuration registers exist. */
  private static boolean isPmpConfiguration(final int number) {
    return number >= Csr.PMPCFG0 && number <= Csr.PMPCFG15 && (number & 1) == 0;
  }

  /** Reads an existing register. Unimplemented optional features read as zero. */
  public long read(final int number) {
    return switch (number) {
      case Csr.FFLAGS -> arithmetic.flags();
      case Csr.FRM -> roundingMode;
      case Csr.FCSR -> roundingMode << 5 | arithmetic.flags();
      case Csr.SSTATUS -> mstatus & SSTATUS_VISIBLE;
      case Csr.SIE -> mie & mideleg;
      case Csr.STVEC -> stvec;
      case Csr.SCOUNTEREN -> scounteren;
      case Csr.SENVCFG -> senvcfg;
      case Csr.SSCRATCH -> sscratch;
      case Csr.SEPC -> sepc;
      case Csr.SCAUSE -> scause;
      case Csr.STVAL -> stval;
      case Csr.SIP -> pending() & mideleg;
      case Csr.SATP -> translator.satp();
      case Csr.MSTATUS -> mstatus;
      case Csr.MISA -> MISA_VALUE;
      case Csr.MEDELEG -> medeleg;
      case Csr.MIDELEG -> mideleg;
      case Csr.MIE -> mie;
      case Csr.MTVEC -> mtvec;
      case Csr.MCOUNTEREN -> mcounteren;
      case Csr.MENVCFG -> menvcfg;
      case Csr.MCOUNTINHIBIT -> mcountinhibit;
      case Csr.MSCRATCH -> mscratch;
      case Csr.MEPC -> mepc;
      case Csr.MCAUSE -> mcause;
      case Csr.MTVAL -> mtval;
      case Csr.MIP -> pending();
      case Csr.MCYCLE, Csr.CYCLE -> cycles + cycleOffset;
      case Csr.MINSTRET, Csr.INSTRET -> retired + retiredOffset;
      case Csr.TIME -> time.getAsLong();
      case Csr.MHARTID -> hartId;
      default -> readProtection(number);
    };
  }

  private long readProtection(final int number) {
    final PhysicalMemoryProtection protection = translator.protection();
    final int address = number - Csr.PMPADDR0;
    if (address >= 0 && address < PhysicalMemoryProtection.ENTRIES) {
      return protection.address(address);
    }
    long value = 0;
    if (number >= Csr.PMPCFG0 && number <= Csr.PMPCFG0 + 2) {
      for (int i = 7; i >= 0; i--) {
        value = value << 8 | protection.configuration((number - Csr.PMPCFG0) * 4 + i);
      }
    }
    return value;
  }

  /** What the set and clear instructions modify: device-driven bits must not become sticky. */
  long readForUpdate(final int number) {
    return number == Csr.MIP ? writtenPending : read(number);
  }

  /** Writes an existing register, ignoring fields that are read-only or unsupported. */
  public void write(final int number, final long value) {
    switch (number) {
      case Csr.FFLAGS -> setFloatingPointControl(roundingMode, value);
      case Csr.FRM -> setFloatingPointControl(value, arithmetic.flags());
      case Csr.FCSR -> setFloatingPointControl(value >>> 5, value);
      case Csr.SSTATUS -> setMstatus(merge(mstatus, value, SSTATUS_WRITABLE));
      case Csr.SIE -> mie = merge(mie, value, mideleg);
      case Csr.STVEC -> stvec = trapVector(value);
      case Csr.SCOUNTEREN -> scounteren = value & 0xFFFF_FFFFL;
      case Csr.SENVCFG -> senvcfg = value & 1;
      case Csr.SSCRATCH -> sscratch = value;
      case Csr.SEPC -> sepc = value & ~1L;
      case Csr.SCAUSE -> scause = value;
      case Csr.STVAL -> stval = value;
      case Csr.SIP ->
          writtenPending = merge(writtenPending, value, mideleg & 1L << Trap.SUPERVISOR_SOFTWARE);
      case Csr.SATP -> translator.setSatp(value);
      case Csr.MSTATUS -> setMstatus(merge(mstatus, withLegalMpp(value), MSTATUS_WRITABLE));
      case Csr.MEDELEG -> medeleg = value & DELEGATABLE_EXCEPTIONS;
      case Csr.MIDELEG -> mideleg = value & SUPERVISOR_INTERRUPTS;
      case Csr.MIE -> mie = value & (SUPERVISOR_INTERRUPTS | MACHINE_INTERRUPTS);
      case Csr.MTVEC -> mtvec = trapVector(value);
      case Csr.MCOUNTEREN -> mcounteren = value & 0xFFFF_FFFFL;
      case Csr.MENVCFG -> menvcfg = value & 1;
      case Csr.MCOUNTINHIBIT -> mcountinhibit = 0;
      case Csr.MSCRATCH -> mscratch = value;
      case Csr.MEPC -> mepc = value & ~1L;
      case Csr.MCAUSE -> mcause = value;
      case Csr.MTVAL -> mtval = value;
      case Csr.MIP -> writtenPending = value & SUPERVISOR_INTERRUPTS;
      // The increment of the writing instruction itself must not show.
      case Csr.MCYCLE -> cycleOffset = value - (cycles + 1);
      case Csr.MINSTRET -> retiredOffset = value - (retired + 1);
      default -> writeProtection(number, value);
    }
  }

  private void writeProtection(final int number, final long value) {
    final PhysicalMemoryProtection protection = translator.protection();
    final int address = number - Csr.PMPADDR0;
    if (address >= 0 && address < PhysicalMemoryProtection.ENTRIES) {
      protection.setAddress(address, value);
      translator.protectionChanged();
    } else if (number >= Csr.PMPCFG0 && number <= Csr.PMPCFG0 + 2) {
      for (int i = 0; i < 8; i++) {
        protection.setConfiguration(
            (number - Csr.PMPCFG0) * 4 + i, (int) (value >>> (8 * i)) & 0xFF);
      }
      translator.protectionChanged();
    }
  }

  private static long merge(final long old, final long value, final long mask) {
    return old & ~mask | value & mask;
  }

  private long withLegalMpp(final long value) {
    final boolean reserved = (value >>> MPP_SHIFT & 3) == 2;
    return reserved ? merge(value, mstatus, MPP) : value;
  }

  private void setMstatus(final long value) {
    mstatus = (value & FS) == FS ? value | STATE_DIRTY : value & ~STATE_DIRTY;
    translator.setExecutableReadable((value & MXR) != 0);
  }

  private void setFloatingPointControl(final long newRoundingMode, final long flags) {
    roundingMode = (int) newRoundingMode & 7;
    arithmetic.setFlags((int) flags & 0x1F);
    markFloatingPointDirty();
  }

  /** Modes 2 and 3 are reserved. */
  private static long trapVector(final long value) {
    return value & ~2L;
  }
}
