package io.github.ghiloufibg.ymir.cpu;

/** Decodes 16-bit and 32-bit instructions into the packed form of {@link Instruction}. */
public final class Decoder {
  private static final int[] LOADS = {
    Op.LB, Op.LH, Op.LW, Op.LD, Op.LBU, Op.LHU, Op.LWU, Op.ILLEGAL
  };
  private static final int[] STORES = {
    Op.SB, Op.SH, Op.SW, Op.SD, Op.ILLEGAL, Op.ILLEGAL, Op.ILLEGAL, Op.ILLEGAL
  };
  private static final int[] BRANCHES = {
    Op.BEQ, Op.BNE, Op.ILLEGAL, Op.ILLEGAL, Op.BLT, Op.BGE, Op.BLTU, Op.BGEU
  };
  private static final int[] INTEGER = {
    Op.ADD, Op.SLL, Op.SLT, Op.SLTU, Op.XOR, Op.SRL, Op.OR, Op.AND
  };
  private static final int[] INTEGER_WORD = {
    Op.ADDW, Op.SLLW, Op.ILLEGAL, Op.ILLEGAL, Op.ILLEGAL, Op.SRLW, Op.ILLEGAL, Op.ILLEGAL
  };
  private static final int[] MULTIPLY = {
    Op.MUL, Op.MULH, Op.MULHSU, Op.MULHU, Op.DIV, Op.DIVU, Op.REM, Op.REMU
  };
  private static final int[] MULTIPLY_WORD = {
    Op.MULW, Op.ILLEGAL, Op.ILLEGAL, Op.ILLEGAL, Op.DIVW, Op.DIVUW, Op.REMW, Op.REMUW
  };
  private static final int[] CONTROL = {
    Op.ILLEGAL, Op.CSRRW, Op.CSRRS, Op.CSRRC, Op.ILLEGAL, Op.CSRRWI, Op.CSRRSI, Op.CSRRCI
  };

  private Decoder() {}

  /** Whether an instruction starting with these 16 bits is 16 bits long. */
  public static boolean isCompressed(final int raw) {
    return (raw & 3) != 3;
  }

  /** Decodes the bits of one instruction. The upper half is ignored for a compressed one. */
  public static long decode(final int raw) {
    if (!isCompressed(raw)) {
      return decodeFull(raw, raw);
    }
    final int half = raw & 0xFFFF;
    return Instruction.asCompressed(decodeFull(CompressedExpander.expand(half), half));
  }

  private static long decodeFull(final int raw, final int original) {
    final int op = operation(raw);
    if (op == Op.ILLEGAL) {
      return Instruction.pack(Op.ILLEGAL, 0, 0, 0, original);
    }
    return Instruction.pack(
        op, raw >>> 7 & 0x1F, raw >>> 15 & 0x1F, raw >>> 20 & 0x1F, immediate(raw, op));
  }

  /** PAUSE is one of the fences that order nothing (Zihintpause). */
  private static int fence(final int raw, final int function3) {
    if (raw == 0x0100_000F) {
      return Op.PAUSE;
    }
    return function3 == 0 ? Op.FENCE : function3 == 1 ? Op.FENCE_I : Op.ILLEGAL;
  }

  private static int operation(final int raw) {
    final int function3 = raw >>> 12 & 7;
    final int function7 = raw >>> 25;
    return switch (raw & 0x7F) {
      case 0x03 -> LOADS[function3];
      case 0x07 -> function3 == 2 ? Op.FLW : function3 == 3 ? Op.FLD : Op.ILLEGAL;
      case 0x0F -> fence(raw, function3);
      case 0x13 -> integerImmediate(function3, function7);
      case 0x17 -> Op.AUIPC;
      case 0x1B -> wordImmediate(function3, function7);
      case 0x23 -> STORES[function3];
      case 0x27 -> function3 == 2 ? Op.FSW : function3 == 3 ? Op.FSD : Op.ILLEGAL;
      case 0x2F -> atomic(function3, raw >>> 27, raw >>> 20 & 0x1F);
      case 0x33 -> integer(function3, function7, INTEGER, MULTIPLY, Op.SUB, Op.SRA);
      case 0x37 -> Op.LUI;
      case 0x3B -> integer(function3, function7, INTEGER_WORD, MULTIPLY_WORD, Op.SUBW, Op.SRAW);
      case 0x43 -> fused(Op.FMADD_S, function7);
      case 0x47 -> fused(Op.FMSUB_S, function7);
      case 0x4B -> fused(Op.FNMSUB_S, function7);
      case 0x4F -> fused(Op.FNMADD_S, function7);
      case 0x53 -> floatingPoint(function3, function7, raw >>> 20 & 0x1F);
      case 0x63 -> BRANCHES[function3];
      case 0x67 -> function3 == 0 ? Op.JALR : Op.ILLEGAL;
      case 0x6F -> Op.JAL;
      case 0x73 -> function3 == 0 ? system(raw) : CONTROL[function3];
      default -> Op.ILLEGAL;
    };
  }

  private static int integerImmediate(final int function3, final int function7) {
    final int shiftKind = function7 >>> 1; // The shift amount takes 6 bits.
    return switch (function3) {
      case 0 -> Op.ADDI;
      case 1 -> shiftKind == 0 ? Op.SLLI : Op.ILLEGAL;
      case 2 -> Op.SLTI;
      case 3 -> Op.SLTIU;
      case 4 -> Op.XORI;
      case 5 -> shiftKind == 0 ? Op.SRLI : shiftKind == 0x10 ? Op.SRAI : Op.ILLEGAL;
      case 6 -> Op.ORI;
      default -> Op.ANDI;
    };
  }

  private static int wordImmediate(final int function3, final int function7) {
    return switch (function3) {
      case 0 -> Op.ADDIW;
      case 1 -> function7 == 0 ? Op.SLLIW : Op.ILLEGAL;
      case 5 -> function7 == 0 ? Op.SRLIW : function7 == 0x20 ? Op.SRAIW : Op.ILLEGAL;
      default -> Op.ILLEGAL;
    };
  }

  private static int integer(
      final int function3,
      final int function7,
      final int[] base,
      final int[] multiply,
      final int subtract,
      final int arithmeticShift) {
    return switch (function7) {
      case 0 -> base[function3];
      case 1 -> multiply[function3];
      case 0x20 -> function3 == 0 ? subtract : function3 == 5 ? arithmeticShift : Op.ILLEGAL;
      default -> Op.ILLEGAL;
    };
  }

  private static int atomic(final int function3, final int function5, final int rs2) {
    if (function3 != 2 && function3 != 3) {
      return Op.ILLEGAL;
    }
    final int word =
        switch (function5) {
          case 0x02 -> rs2 == 0 ? Op.LR_W : Op.ILLEGAL;
          case 0x03 -> Op.SC_W;
          case 0x01 -> Op.AMOSWAP_W;
          case 0x00 -> Op.AMOADD_W;
          case 0x04 -> Op.AMOXOR_W;
          case 0x0C -> Op.AMOAND_W;
          case 0x08 -> Op.AMOOR_W;
          case 0x10 -> Op.AMOMIN_W;
          case 0x14 -> Op.AMOMAX_W;
          case 0x18 -> Op.AMOMINU_W;
          case 0x1C -> Op.AMOMAXU_W;
          default -> Op.ILLEGAL;
        };
    return word == Op.ILLEGAL || function3 == 2 ? word : word + (Op.LR_D - Op.LR_W);
  }

  private static int fused(final int single, final int function7) {
    return switch (function7 & 3) {
      case 0 -> single;
      case 1 -> single + Op.TO_DOUBLE;
      default -> Op.ILLEGAL;
    };
  }

  private static int floatingPoint(final int function3, final int function7, final int rs2) {
    final int format = function7 & 3;
    if (format > 1) {
      return Op.ILLEGAL;
    }
    final int function5 = function7 >>> 2;
    if (function5 == 0x08) {
      return format == 0 && rs2 == 1
          ? Op.FCVT_S_D
          : format == 1 && rs2 == 0 ? Op.FCVT_D_S : Op.ILLEGAL;
    }
    final int single =
        switch (function5) {
          case 0x00 -> Op.FADD_S;
          case 0x01 -> Op.FSUB_S;
          case 0x02 -> Op.FMUL_S;
          case 0x03 -> Op.FDIV_S;
          case 0x0B -> rs2 == 0 ? Op.FSQRT_S : Op.ILLEGAL;
          case 0x04 -> function3 < 3 ? Op.FSGNJ_S + function3 : Op.ILLEGAL;
          case 0x05 -> function3 < 2 ? Op.FMIN_S + function3 : Op.ILLEGAL;
          case 0x14 -> function3 < 3 ? Op.FLE_S - function3 : Op.ILLEGAL;
          case 0x18 -> rs2 < 4 ? Op.FCVT_W_S + rs2 : Op.ILLEGAL;
          case 0x1A -> rs2 < 4 ? Op.FCVT_S_W + rs2 : Op.ILLEGAL;
          case 0x1C ->
              rs2 != 0 || function3 > 1 ? Op.ILLEGAL : function3 == 0 ? Op.FMV_X_W : Op.FCLASS_S;
          case 0x1E -> rs2 == 0 && function3 == 0 ? Op.FMV_W_X : Op.ILLEGAL;
          default -> Op.ILLEGAL;
        };
    if (single == Op.ILLEGAL || format == 0) {
      return single;
    }
    return single + (Op.writesInteger(single) ? Op.FCVT_W_D - Op.FCVT_W_S : Op.TO_DOUBLE);
  }

  /** The rounding mode, or 0 where the field is a part of the operation code. */
  private static int roundingMode(final int raw) {
    final int function5 = raw >>> 27;
    final boolean isPartOfCode =
        (raw & 0x7F) == 0x53
            && (function5 == 0x04
                || function5 == 0x05
                || function5 == 0x14
                || function5 == 0x1C
                || function5 == 0x1E);
    return isPartOfCode ? 0 : raw >>> 12 & 7;
  }

  private static int system(final int raw) {
    if (raw >>> 25 == 0x09 && (raw >>> 7 & 0x1F) == 0) {
      return Op.SFENCE_VMA;
    }
    return switch (raw) {
      case 0x0000_0073 -> Op.ECALL;
      case 0x0010_0073 -> Op.EBREAK;
      case 0x1020_0073 -> Op.SRET;
      case 0x1050_0073 -> Op.WFI;
      case 0x3020_0073 -> Op.MRET;
      default -> Op.ILLEGAL;
    };
  }

  private static int immediate(final int raw, final int op) {
    return switch (raw & 0x7F) {
      case 0x17, 0x37 -> raw & 0xFFFF_F000;
      case 0x23, 0x27 -> raw >> 25 << 5 | raw >>> 7 & 0x1F;
      case 0x43, 0x47, 0x4B, 0x4F, 0x53 -> raw >>> 27 << 3 | roundingMode(raw);
      case 0x63 ->
          raw >> 31 << 12
              | (raw >>> 7 & 1) << 11
              | (raw >>> 25 & 0x3F) << 5
              | (raw >>> 8 & 0xF) << 1;
      case 0x6F ->
          raw >> 31 << 20 | raw & 0xFF000 | (raw >>> 20 & 1) << 11 | (raw >>> 21 & 0x3FF) << 1;
      case 0x73 -> raw >>> 20; // The number of the control register.
      default ->
          switch (op) {
            case Op.SLLI, Op.SRLI, Op.SRAI -> raw >>> 20 & 0x3F;
            case Op.SLLIW, Op.SRLIW, Op.SRAIW -> raw >>> 20 & 0x1F;
            default -> raw >> 20;
          };
    };
  }
}
