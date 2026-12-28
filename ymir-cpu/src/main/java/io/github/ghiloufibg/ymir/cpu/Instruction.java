package io.github.ghiloufibg.ymir.cpu;

/**
 * A decoded instruction packed into one long, so that decoding and caching never allocate.
 *
 * <pre>
 * 63      32 31  25 24         23  19 18  14 13   8 7    0
 * immediate  0      compressed rs2    rs1    rd     op
 * </pre>
 *
 * An rd of x0 is stored as {@link #DISCARD}, a register that exists only to absorb writes. Zero is
 * never a valid instruction.
 */
public final class Instruction {
  static final int DISCARD = 32;

  private Instruction() {}

  static long pack(final int op, final int rd, final int rs1, final int rs2, final int immediate) {
    final int target = rd == 0 ? DISCARD : rd;
    return ((long) immediate << 32) | (rs2 << 19) | (rs1 << 14) | (target << 8) | op;
  }

  static long asCompressed(final long instruction) {
    return instruction | 1L << 24;
  }

  public static int op(final long instruction) {
    return (int) instruction & 0xFF;
  }

  /** The destination register, {@link #DISCARD} for x0. */
  static int target(final long instruction) {
    return (int) instruction >>> 8 & 0x3F;
  }

  public static int rd(final long instruction) {
    return target(instruction) & 0x1F;
  }

  public static int rs1(final long instruction) {
    return (int) instruction >>> 14 & 0x1F;
  }

  public static int rs2(final long instruction) {
    return (int) instruction >>> 19 & 0x1F;
  }

  public static long immediate(final long instruction) {
    return instruction >> 32;
  }

  /** 2 or 4 bytes. */
  public static int length(final long instruction) {
    return 4 - ((int) instruction >>> 23 & 2);
  }
}
