package io.github.ghiloufibg.ymir.cpu;

/** Arithmetic whose RISC-V definition differs from the Java operators. */
final class Arithmetic {
  private Arithmetic() {}

  static long multiplyHighSignedUnsigned(final long signed, final long unsigned) {
    // Reading the unsigned operand as signed lowers the product by signed * 2^64 if its top bit is
    // set.
    return Math.multiplyHigh(signed, unsigned) + (signed & unsigned >> 63);
  }

  /** Division by zero gives all ones. The one overflow wraps, as it does in Java. */
  static long divide(final long a, final long b) {
    return b == 0 ? -1 : a / b;
  }

  static long divideUnsigned(final long a, final long b) {
    return b == 0 ? -1 : Long.divideUnsigned(a, b);
  }

  /** The remainder of a division by zero is the dividend. */
  static long remainder(final long a, final long b) {
    return b == 0 ? a : a % b;
  }

  static long remainderUnsigned(final long a, final long b) {
    return b == 0 ? a : Long.remainderUnsigned(a, b);
  }

  static int divide(final int a, final int b) {
    return b == 0 ? -1 : a / b;
  }

  static int divideUnsigned(final int a, final int b) {
    return b == 0 ? -1 : Integer.divideUnsigned(a, b);
  }

  static int remainder(final int a, final int b) {
    return b == 0 ? a : a % b;
  }

  static int remainderUnsigned(final int a, final int b) {
    return b == 0 ? a : Integer.remainderUnsigned(a, b);
  }

  /** Takes the word form of the operation. Sign extension preserves the order of words. */
  static long atomicResult(final int wordOp, final long old, final long operand) {
    return switch (wordOp) {
      case Op.AMOSWAP_W -> operand;
      case Op.AMOADD_W -> old + operand;
      case Op.AMOXOR_W -> old ^ operand;
      case Op.AMOAND_W -> old & operand;
      case Op.AMOOR_W -> old | operand;
      case Op.AMOMIN_W -> Math.min(old, operand);
      case Op.AMOMAX_W -> Math.max(old, operand);
      case Op.AMOMINU_W -> Long.compareUnsigned(old, operand) < 0 ? old : operand;
      default -> Long.compareUnsigned(old, operand) > 0 ? old : operand;
    };
  }
}
