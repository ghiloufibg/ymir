package io.github.ghiloufibg.ymir.cpu;

import java.util.List;

/**
 * Operation codes of decoded instructions. Contiguous ints, so that switches become jump tables.
 */
public final class Op {
  public static final int ILLEGAL = 1;
  public static final int LUI = 2;
  public static final int AUIPC = 3;
  public static final int JAL = 4;
  public static final int JALR = 5;
  public static final int BEQ = 6;
  public static final int BNE = 7;
  public static final int BLT = 8;
  public static final int BGE = 9;
  public static final int BLTU = 10;
  public static final int BGEU = 11;
  public static final int LB = 12;
  public static final int LH = 13;
  public static final int LW = 14;
  public static final int LD = 15;
  public static final int LBU = 16;
  public static final int LHU = 17;
  public static final int LWU = 18;
  public static final int SB = 19;
  public static final int SH = 20;
  public static final int SW = 21;
  public static final int SD = 22;
  public static final int ADDI = 23;
  public static final int SLTI = 24;
  public static final int SLTIU = 25;
  public static final int XORI = 26;
  public static final int ORI = 27;
  public static final int ANDI = 28;
  public static final int SLLI = 29;
  public static final int SRLI = 30;
  public static final int SRAI = 31;
  public static final int ADDIW = 32;
  public static final int SLLIW = 33;
  public static final int SRLIW = 34;
  public static final int SRAIW = 35;
  public static final int ADD = 36;
  public static final int SUB = 37;
  public static final int SLL = 38;
  public static final int SLT = 39;
  public static final int SLTU = 40;
  public static final int XOR = 41;
  public static final int SRL = 42;
  public static final int SRA = 43;
  public static final int OR = 44;
  public static final int AND = 45;
  public static final int ADDW = 46;
  public static final int SUBW = 47;
  public static final int SLLW = 48;
  public static final int SRLW = 49;
  public static final int SRAW = 50;
  public static final int MUL = 51;
  public static final int MULH = 52;
  public static final int MULHSU = 53;
  public static final int MULHU = 54;
  public static final int DIV = 55;
  public static final int DIVU = 56;
  public static final int REM = 57;
  public static final int REMU = 58;
  public static final int MULW = 59;
  public static final int DIVW = 60;
  public static final int DIVUW = 61;
  public static final int REMW = 62;
  public static final int REMUW = 63;
  public static final int FENCE = 64;
  public static final int FENCE_I = 65;
  public static final int PAUSE = 66;
  public static final int ECALL = 67;
  public static final int EBREAK = 68;
  public static final int MRET = 69;
  public static final int SRET = 70;
  public static final int WFI = 71;
  public static final int SFENCE_VMA = 72;
  public static final int CSRRW = 73;
  public static final int CSRRS = 74;
  public static final int CSRRC = 75;
  public static final int CSRRWI = 76;
  public static final int CSRRSI = 77;
  public static final int CSRRCI = 78;
  public static final int LR_W = 79;
  public static final int SC_W = 80;
  public static final int AMOSWAP_W = 81;
  public static final int AMOADD_W = 82;
  public static final int AMOXOR_W = 83;
  public static final int AMOAND_W = 84;
  public static final int AMOOR_W = 85;
  public static final int AMOMIN_W = 86;
  public static final int AMOMAX_W = 87;
  public static final int AMOMINU_W = 88;
  public static final int AMOMAXU_W = 89;
  public static final int LR_D = 90;
  public static final int SC_D = 91;
  public static final int AMOSWAP_D = 92;
  public static final int AMOADD_D = 93;
  public static final int AMOXOR_D = 94;
  public static final int AMOAND_D = 95;
  public static final int AMOOR_D = 96;
  public static final int AMOMIN_D = 97;
  public static final int AMOMAX_D = 98;
  public static final int AMOMINU_D = 99;
  public static final int AMOMAXU_D = 100;
  public static final int FLW = 101;
  public static final int FLD = 102;
  public static final int FSW = 103;
  public static final int FSD = 104;
  public static final int FMADD_S = 105;
  public static final int FMSUB_S = 106;
  public static final int FNMSUB_S = 107;
  public static final int FNMADD_S = 108;
  public static final int FADD_S = 109;
  public static final int FSUB_S = 110;
  public static final int FMUL_S = 111;
  public static final int FDIV_S = 112;
  public static final int FSQRT_S = 113;
  public static final int FSGNJ_S = 114;
  public static final int FSGNJN_S = 115;
  public static final int FSGNJX_S = 116;
  public static final int FMIN_S = 117;
  public static final int FMAX_S = 118;
  public static final int FCVT_S_W = 119;
  public static final int FCVT_S_WU = 120;
  public static final int FCVT_S_L = 121;
  public static final int FCVT_S_LU = 122;
  public static final int FMV_W_X = 123;
  public static final int FMADD_D = 124;
  public static final int FMSUB_D = 125;
  public static final int FNMSUB_D = 126;
  public static final int FNMADD_D = 127;
  public static final int FADD_D = 128;
  public static final int FSUB_D = 129;
  public static final int FMUL_D = 130;
  public static final int FDIV_D = 131;
  public static final int FSQRT_D = 132;
  public static final int FSGNJ_D = 133;
  public static final int FSGNJN_D = 134;
  public static final int FSGNJX_D = 135;
  public static final int FMIN_D = 136;
  public static final int FMAX_D = 137;
  public static final int FCVT_D_W = 138;
  public static final int FCVT_D_WU = 139;
  public static final int FCVT_D_L = 140;
  public static final int FCVT_D_LU = 141;
  public static final int FMV_D_X = 142;
  public static final int FCVT_S_D = 143;
  public static final int FCVT_D_S = 144;
  public static final int FCVT_W_S = 145;
  public static final int FCVT_WU_S = 146;
  public static final int FCVT_L_S = 147;
  public static final int FCVT_LU_S = 148;
  public static final int FMV_X_W = 149;
  public static final int FEQ_S = 150;
  public static final int FLT_S = 151;
  public static final int FLE_S = 152;
  public static final int FCLASS_S = 153;
  public static final int FCVT_W_D = 154;
  public static final int FCVT_WU_D = 155;
  public static final int FCVT_L_D = 156;
  public static final int FCVT_LU_D = 157;
  public static final int FMV_X_D = 158;
  public static final int FEQ_D = 159;
  public static final int FLT_D = 160;
  public static final int FLE_D = 161;
  public static final int FCLASS_D = 162;

  /** Added to a single precision operation, up to FMV_W_X, to get the double precision one. */
  static final int TO_DOUBLE = FMADD_D - FMADD_S;

  private static final List<String> NAMES =
      List.of(
          "illegal",
          "lui",
          "auipc",
          "jal",
          "jalr",
          "beq",
          "bne",
          "blt",
          "bge",
          "bltu",
          "bgeu",
          "lb",
          "lh",
          "lw",
          "ld",
          "lbu",
          "lhu",
          "lwu",
          "sb",
          "sh",
          "sw",
          "sd",
          "addi",
          "slti",
          "sltiu",
          "xori",
          "ori",
          "andi",
          "slli",
          "srli",
          "srai",
          "addiw",
          "slliw",
          "srliw",
          "sraiw",
          "add",
          "sub",
          "sll",
          "slt",
          "sltu",
          "xor",
          "srl",
          "sra",
          "or",
          "and",
          "addw",
          "subw",
          "sllw",
          "srlw",
          "sraw",
          "mul",
          "mulh",
          "mulhsu",
          "mulhu",
          "div",
          "divu",
          "rem",
          "remu",
          "mulw",
          "divw",
          "divuw",
          "remw",
          "remuw",
          "fence",
          "fence.i",
          "pause",
          "ecall",
          "ebreak",
          "mret",
          "sret",
          "wfi",
          "sfence.vma",
          "csrrw",
          "csrrs",
          "csrrc",
          "csrrwi",
          "csrrsi",
          "csrrci",
          "lr.w",
          "sc.w",
          "amoswap.w",
          "amoadd.w",
          "amoxor.w",
          "amoand.w",
          "amoor.w",
          "amomin.w",
          "amomax.w",
          "amominu.w",
          "amomaxu.w",
          "lr.d",
          "sc.d",
          "amoswap.d",
          "amoadd.d",
          "amoxor.d",
          "amoand.d",
          "amoor.d",
          "amomin.d",
          "amomax.d",
          "amominu.d",
          "amomaxu.d",
          "flw",
          "fld",
          "fsw",
          "fsd",
          "fmadd.s",
          "fmsub.s",
          "fnmsub.s",
          "fnmadd.s",
          "fadd.s",
          "fsub.s",
          "fmul.s",
          "fdiv.s",
          "fsqrt.s",
          "fsgnj.s",
          "fsgnjn.s",
          "fsgnjx.s",
          "fmin.s",
          "fmax.s",
          "fcvt.s.w",
          "fcvt.s.wu",
          "fcvt.s.l",
          "fcvt.s.lu",
          "fmv.w.x",
          "fmadd.d",
          "fmsub.d",
          "fnmsub.d",
          "fnmadd.d",
          "fadd.d",
          "fsub.d",
          "fmul.d",
          "fdiv.d",
          "fsqrt.d",
          "fsgnj.d",
          "fsgnjn.d",
          "fsgnjx.d",
          "fmin.d",
          "fmax.d",
          "fcvt.d.w",
          "fcvt.d.wu",
          "fcvt.d.l",
          "fcvt.d.lu",
          "fmv.d.x",
          "fcvt.s.d",
          "fcvt.d.s",
          "fcvt.w.s",
          "fcvt.wu.s",
          "fcvt.l.s",
          "fcvt.lu.s",
          "fmv.x.w",
          "feq.s",
          "flt.s",
          "fle.s",
          "fclass.s",
          "fcvt.w.d",
          "fcvt.wu.d",
          "fcvt.l.d",
          "fcvt.lu.d",
          "fmv.x.d",
          "feq.d",
          "flt.d",
          "fle.d",
          "fclass.d");

  private Op() {}

  /** Whether the instruction belongs to the F or D extension. */
  public static boolean isFloatingPoint(final int op) {
    return op >= FLW;
  }

  /** Whether a floating-point instruction has an integer register as its destination. */
  public static boolean writesInteger(final int op) {
    return op >= FCVT_W_S;
  }

  /** Whether a floating-point instruction has an integer register as its first operand. */
  public static boolean readsInteger(final int op) {
    return op >= FLW && op <= FSD
        || op >= FCVT_S_W && op <= FMV_W_X
        || op >= FCVT_D_W && op <= FMV_D_X;
  }

  /** How many operands a floating-point instruction that does not access memory has. */
  public static int floatingPointOperands(final int op) {
    final int anyFormat = op >= FMADD_D && op <= FMV_D_X ? op - TO_DOUBLE : op;
    if (anyFormat >= FMADD_S && anyFormat <= FNMADD_S) {
      return 3;
    }
    final boolean computes = anyFormat >= FADD_S && anyFormat <= FMAX_S && anyFormat != FSQRT_S;
    final boolean compares = op >= FEQ_S && op <= FLE_S || op >= FEQ_D && op <= FLE_D;
    return computes || compares ? 2 : 1;
  }

  /** The assembly mnemonic. */
  public static String name(final int op) {
    return NAMES.get(op - 1);
  }
}
