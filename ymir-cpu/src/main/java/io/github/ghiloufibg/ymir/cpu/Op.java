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
  public static final int ECALL = 66;
  public static final int EBREAK = 67;
  public static final int MRET = 68;
  public static final int SRET = 69;
  public static final int WFI = 70;
  public static final int SFENCE_VMA = 71;
  public static final int CSRRW = 72;
  public static final int CSRRS = 73;
  public static final int CSRRC = 74;
  public static final int CSRRWI = 75;
  public static final int CSRRSI = 76;
  public static final int CSRRCI = 77;
  public static final int LR_W = 78;
  public static final int SC_W = 79;
  public static final int AMOSWAP_W = 80;
  public static final int AMOADD_W = 81;
  public static final int AMOXOR_W = 82;
  public static final int AMOAND_W = 83;
  public static final int AMOOR_W = 84;
  public static final int AMOMIN_W = 85;
  public static final int AMOMAX_W = 86;
  public static final int AMOMINU_W = 87;
  public static final int AMOMAXU_W = 88;
  public static final int LR_D = 89;
  public static final int SC_D = 90;
  public static final int AMOSWAP_D = 91;
  public static final int AMOADD_D = 92;
  public static final int AMOXOR_D = 93;
  public static final int AMOAND_D = 94;
  public static final int AMOOR_D = 95;
  public static final int AMOMIN_D = 96;
  public static final int AMOMAX_D = 97;
  public static final int AMOMINU_D = 98;
  public static final int AMOMAXU_D = 99;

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
          "amomaxu.d");

  private Op() {}

  /** The assembly mnemonic. */
  public static String name(final int op) {
    return NAMES.get(op - 1);
  }
}
