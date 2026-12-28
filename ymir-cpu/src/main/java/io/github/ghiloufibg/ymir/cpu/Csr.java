package io.github.ghiloufibg.ymir.cpu;

/** Control register numbers. */
public final class Csr {
  public static final int FFLAGS = 0x001;
  public static final int FRM = 0x002;
  public static final int FCSR = 0x003;
  public static final int SSTATUS = 0x100;
  public static final int SIE = 0x104;
  public static final int STVEC = 0x105;
  public static final int SCOUNTEREN = 0x106;
  public static final int SENVCFG = 0x10A;
  public static final int SSCRATCH = 0x140;
  public static final int SEPC = 0x141;
  public static final int SCAUSE = 0x142;
  public static final int STVAL = 0x143;
  public static final int SIP = 0x144;
  public static final int SATP = 0x180;
  public static final int MSTATUS = 0x300;
  public static final int MISA = 0x301;
  public static final int MEDELEG = 0x302;
  public static final int MIDELEG = 0x303;
  public static final int MIE = 0x304;
  public static final int MTVEC = 0x305;
  public static final int MCOUNTEREN = 0x306;
  public static final int MENVCFG = 0x30A;
  public static final int MCOUNTINHIBIT = 0x320;
  static final int MHPMEVENT3 = 0x323;
  static final int MHPMEVENT31 = 0x33F;
  public static final int MSCRATCH = 0x340;
  public static final int MEPC = 0x341;
  public static final int MCAUSE = 0x342;
  public static final int MTVAL = 0x343;
  public static final int MIP = 0x344;
  static final int PMPCFG0 = 0x3A0;
  static final int PMPCFG15 = 0x3AF;
  static final int PMPADDR0 = 0x3B0;
  static final int PMPADDR63 = 0x3EF;
  static final int TSELECT = 0x7A0;
  static final int TDATA3 = 0x7A3;
  public static final int MCYCLE = 0xB00;
  public static final int MINSTRET = 0xB02;
  static final int MHPMCOUNTER3 = 0xB03;
  static final int MHPMCOUNTER31 = 0xB1F;
  public static final int CYCLE = 0xC00;
  public static final int TIME = 0xC01;
  public static final int INSTRET = 0xC02;
  static final int HPMCOUNTER31 = 0xC1F;
  public static final int MVENDORID = 0xF11;
  public static final int MARCHID = 0xF12;
  public static final int MIMPID = 0xF13;
  public static final int MHARTID = 0xF14;
  static final int MCONFIGPTR = 0xF15;

  private Csr() {}
}
