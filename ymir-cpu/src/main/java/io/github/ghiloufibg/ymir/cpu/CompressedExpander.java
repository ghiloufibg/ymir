package io.github.ghiloufibg.ymir.cpu;

/**
 * Expands 16-bit instructions to the 32-bit instruction each one stands for (unprivileged
 * specification, chapter "C").
 */
final class CompressedExpander {
  static final int ILLEGAL = 0;

  private static final int SP = 2;
  private static final int LOAD = 0x03;
  private static final int LOAD_FP = 0x07;
  private static final int OP_IMM = 0x13;
  private static final int OP_IMM_32 = 0x1B;
  private static final int STORE = 0x23;
  private static final int STORE_FP = 0x27;
  private static final int OP = 0x33;
  private static final int LUI = 0x37;
  private static final int OP_32 = 0x3B;
  private static final int BRANCH = 0x63;
  private static final int JALR = 0x67;
  private static final int JAL = 0x6F;
  private static final int EBREAK = 0x0010_0073;

  private CompressedExpander() {}

  static int expand(final int c) {
    final int function = c >>> 13 & 7;
    return switch (c & 3) {
      case 0 -> quadrant0(c, function);
      case 1 -> quadrant1(c, function);
      default -> quadrant2(c, function);
    };
  }

  private static int quadrant0(final int c, final int function) {
    final int rd = shortRegister(c >>> 2);
    final int rs1 = shortRegister(c >>> 7);
    final int wordOffset = bits(c, 10, 3) << 3 | bits(c, 6, 1) << 2 | bits(c, 5, 1) << 6;
    final int doubleOffset = bits(c, 10, 3) << 3 | bits(c, 5, 2) << 6;
    return switch (function) {
      case 0 -> {
        final int immediate =
            bits(c, 11, 2) << 4 | bits(c, 7, 4) << 6 | bits(c, 6, 1) << 2 | bits(c, 5, 1) << 3;
        yield immediate == 0 ? ILLEGAL : iType(OP_IMM, 0, rd, SP, immediate);
      }
      case 1 -> iType(LOAD_FP, 3, rd, rs1, doubleOffset);
      case 2 -> iType(LOAD, 2, rd, rs1, wordOffset);
      case 3 -> iType(LOAD, 3, rd, rs1, doubleOffset);
      case 5 -> sType(STORE_FP, 3, rs1, rd, doubleOffset);
      case 6 -> sType(STORE, 2, rs1, rd, wordOffset);
      case 7 -> sType(STORE, 3, rs1, rd, doubleOffset);
      default -> ILLEGAL;
    };
  }

  private static int quadrant1(final int c, final int function) {
    final int rd = bits(c, 7, 5);
    final int immediate = signed(bits(c, 12, 1) << 5 | bits(c, 2, 5), 6);
    return switch (function) {
      case 0 -> iType(OP_IMM, 0, rd, rd, immediate);
      case 1 -> rd == 0 ? ILLEGAL : iType(OP_IMM_32, 0, rd, rd, immediate);
      case 2 -> iType(OP_IMM, 0, rd, 0, immediate);
      case 3 -> rd == SP ? addStackPointer(c) : loadUpper(rd, immediate);
      case 4 -> arithmetic(c, immediate);
      case 5 -> jump(c);
      case 6 -> branch(c, 0);
      default -> branch(c, 1);
    };
  }

  private static int addStackPointer(final int c) {
    final int immediate =
        signed(
            bits(c, 12, 1) << 9
                | bits(c, 6, 1) << 4
                | bits(c, 5, 1) << 6
                | bits(c, 3, 2) << 7
                | bits(c, 2, 1) << 5,
            10);
    return immediate == 0 ? ILLEGAL : iType(OP_IMM, 0, SP, SP, immediate);
  }

  private static int loadUpper(final int rd, final int immediate) {
    return immediate == 0 ? ILLEGAL : immediate << 12 | rd << 7 | LUI;
  }

  private static int arithmetic(final int c, final int immediate) {
    final int rd = shortRegister(c >>> 7);
    final int rs2 = shortRegister(c >>> 2);
    final int shift = immediate & 0x3F;
    return switch (bits(c, 10, 2)) {
      case 0 -> iType(OP_IMM, 5, rd, rd, shift);
      case 1 -> iType(OP_IMM, 5, rd, rd, shift | 0x400);
      case 2 -> iType(OP_IMM, 7, rd, rd, immediate);
      default ->
          switch (bits(c, 12, 1) << 2 | bits(c, 5, 2)) {
            case 0 -> rType(OP, 0, 0x20, rd, rd, rs2);
            case 1 -> rType(OP, 4, 0, rd, rd, rs2);
            case 2 -> rType(OP, 6, 0, rd, rd, rs2);
            case 3 -> rType(OP, 7, 0, rd, rd, rs2);
            case 4 -> rType(OP_32, 0, 0x20, rd, rd, rs2);
            case 5 -> rType(OP_32, 0, 0, rd, rd, rs2);
            default -> ILLEGAL;
          };
    };
  }

  private static int jump(final int c) {
    final int offset =
        signed(
            bits(c, 12, 1) << 11
                | bits(c, 11, 1) << 4
                | bits(c, 9, 2) << 8
                | bits(c, 8, 1) << 10
                | bits(c, 7, 1) << 6
                | bits(c, 6, 1) << 7
                | bits(c, 3, 3) << 1
                | bits(c, 2, 1) << 5,
            12);
    return bits(offset, 20, 1) << 31
        | bits(offset, 1, 10) << 21
        | bits(offset, 11, 1) << 20
        | bits(offset, 12, 8) << 12
        | JAL;
  }

  private static int branch(final int c, final int function) {
    final int offset =
        signed(
            bits(c, 12, 1) << 8
                | bits(c, 10, 2) << 3
                | bits(c, 5, 2) << 6
                | bits(c, 3, 2) << 1
                | bits(c, 2, 1) << 5,
            9);
    return bits(offset, 12, 1) << 31
        | bits(offset, 5, 6) << 25
        | shortRegister(c >>> 7) << 15
        | function << 12
        | bits(offset, 1, 4) << 8
        | bits(offset, 11, 1) << 7
        | BRANCH;
  }

  private static int quadrant2(final int c, final int function) {
    final int rd = bits(c, 7, 5);
    final int rs2 = bits(c, 2, 5);
    final int doubleLoadOffset = bits(c, 12, 1) << 5 | bits(c, 5, 2) << 3 | bits(c, 2, 3) << 6;
    final int doubleStoreOffset = bits(c, 10, 3) << 3 | bits(c, 7, 3) << 6;
    return switch (function) {
      case 0 -> iType(OP_IMM, 1, rd, rd, bits(c, 12, 1) << 5 | rs2);
      case 1 -> iType(LOAD_FP, 3, rd, SP, doubleLoadOffset);
      case 2 -> {
        final int offset = bits(c, 12, 1) << 5 | bits(c, 4, 3) << 2 | bits(c, 2, 2) << 6;
        yield rd == 0 ? ILLEGAL : iType(LOAD, 2, rd, SP, offset);
      }
      case 3 -> rd == 0 ? ILLEGAL : iType(LOAD, 3, rd, SP, doubleLoadOffset);
      case 4 -> registerJumpOrMove(bits(c, 12, 1), rd, rs2);
      case 5 -> sType(STORE_FP, 3, SP, rs2, doubleStoreOffset);
      case 6 -> sType(STORE, 2, SP, rs2, bits(c, 9, 4) << 2 | bits(c, 7, 2) << 6);
      case 7 -> sType(STORE, 3, SP, rs2, doubleStoreOffset);
      default -> ILLEGAL;
    };
  }

  private static int registerJumpOrMove(final int link, final int rd, final int rs2) {
    if (rs2 != 0) {
      return rType(OP, 0, 0, rd, link == 0 ? 0 : rd, rs2);
    }
    if (rd == 0) {
      return link == 0 ? ILLEGAL : EBREAK;
    }
    return iType(JALR, 0, link, rd, 0);
  }

  private static int bits(final int value, final int from, final int count) {
    return value >>> from & (1 << count) - 1;
  }

  private static int signed(final int value, final int width) {
    return value << (32 - width) >> (32 - width);
  }

  /** The 3-bit register fields address x8 to x15. */
  private static int shortRegister(final int field) {
    return (field & 7) + 8;
  }

  private static int iType(
      final int opcode, final int function, final int rd, final int rs1, final int immediate) {
    return immediate << 20 | rs1 << 15 | function << 12 | rd << 7 | opcode;
  }

  private static int sType(
      final int opcode, final int function, final int rs1, final int rs2, final int immediate) {
    return (immediate >> 5) << 25
        | rs2 << 20
        | rs1 << 15
        | function << 12
        | (immediate & 0x1F) << 7
        | opcode;
  }

  private static int rType(
      final int opcode,
      final int function,
      final int function7,
      final int rd,
      final int rs1,
      final int rs2) {
    return function7 << 25 | rs2 << 20 | rs1 << 15 | function << 12 | rd << 7 | opcode;
  }
}
