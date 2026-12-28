package io.github.ghiloufibg.ymir.debugger;

import io.github.ghiloufibg.ymir.cpu.Decoder;
import io.github.ghiloufibg.ymir.cpu.Instruction;
import io.github.ghiloufibg.ymir.cpu.Op;

/** Turns instructions into assembly, always naming the full instruction of a compressed one. */
public final class Disassembler {
  private static final String[] REGISTERS = {
    "zero", "ra", "sp", "gp", "tp", "t0", "t1", "t2", "s0", "s1", "a0", "a1", "a2", "a3", "a4",
    "a5", "a6", "a7", "s2", "s3", "s4", "s5", "s6", "s7", "s8", "s9", "s10", "s11", "t3", "t4",
    "t5", "t6"
  };

  private static final String[] FLOATING_POINT_REGISTERS = {
    "ft0", "ft1", "ft2", "ft3", "ft4", "ft5", "ft6", "ft7", "fs0", "fs1", "fa0", "fa1", "fa2",
    "fa3", "fa4", "fa5", "fa6", "fa7", "fs2", "fs3", "fs4", "fs5", "fs6", "fs7", "fs8", "fs9",
    "fs10", "fs11", "ft8", "ft9", "ft10", "ft11"
  };

  /** Rounding to nearest and the mode in frm are the usual ones, so they are not shown. */
  private static final String[] ROUNDING_MODES = {
    "", ", rtz", ", rdn", ", rup", ", rmm", ", invalid", ", invalid", ""
  };

  private final SymbolTable symbols;

  public Disassembler(final SymbolTable symbols) {
    this.symbols = symbols;
  }

  public static String registerName(final int number) {
    return REGISTERS[number];
  }

  public static String floatingPointRegisterName(final int number) {
    return FLOATING_POINT_REGISTERS[number];
  }

  public String disassemble(final int raw, final long pc) {
    final long instruction = Decoder.decode(raw);
    final int op = Instruction.op(instruction);
    final String operands = operands(instruction, op, pc);
    return operands.isEmpty() ? Op.name(op) : "%-10s %s".formatted(Op.name(op), operands);
  }

  private String operands(final long instruction, final int op, final long pc) {
    final String rd = REGISTERS[Instruction.rd(instruction)];
    final String rs1 = REGISTERS[Instruction.rs1(instruction)];
    final String rs2 = REGISTERS[Instruction.rs2(instruction)];
    final long immediate = Instruction.immediate(instruction);
    if (Op.isFloatingPoint(op)) {
      return floatingPointOperands(instruction, op);
    }
    if (op == Op.ILLEGAL || op == Op.FENCE || op == Op.FENCE_I) {
      return "";
    }
    if (op == Op.LUI || op == Op.AUIPC) {
      return "%s, 0x%x".formatted(rd, immediate >>> 12 & 0xFFFFF);
    }
    if (op == Op.JAL) {
      return "%s, %s".formatted(rd, symbols.describe(pc + immediate));
    }
    if (op >= Op.BEQ && op <= Op.BGEU) {
      return "%s, %s, %s".formatted(rs1, rs2, symbols.describe(pc + immediate));
    }
    if (op == Op.JALR || (op >= Op.LB && op <= Op.LWU)) {
      return "%s, %d(%s)".formatted(rd, immediate, rs1);
    }
    if (op >= Op.SB && op <= Op.SD) {
      return "%s, %d(%s)".formatted(rs2, immediate, rs1);
    }
    if (op >= Op.ADDI && op <= Op.SRAIW) {
      return "%s, %s, %d".formatted(rd, rs1, immediate);
    }
    if (op >= Op.ADD && op <= Op.REMUW) {
      return "%s, %s, %s".formatted(rd, rs1, rs2);
    }
    if (op == Op.SFENCE_VMA) {
      return "%s, %s".formatted(rs1, rs2);
    }
    if (op >= Op.CSRRW && op <= Op.CSRRC) {
      return "%s, %s, %s".formatted(rd, ControlRegisterNames.name((int) immediate), rs1);
    }
    if (op >= Op.CSRRWI && op <= Op.CSRRCI) {
      return "%s, %s, %d"
          .formatted(rd, ControlRegisterNames.name((int) immediate), Instruction.rs1(instruction));
    }
    if (op == Op.LR_W || op == Op.LR_D) {
      return "%s, (%s)".formatted(rd, rs1);
    }
    return op >= Op.LR_W ? "%s, %s, (%s)".formatted(rd, rs2, rs1) : "";
  }

  private static String floatingPointOperands(final long instruction, final int op) {
    final int rd = Instruction.rd(instruction);
    final int rs1 = Instruction.rs1(instruction);
    final String first = Op.readsInteger(op) ? REGISTERS[rs1] : FLOATING_POINT_REGISTERS[rs1];
    final String second = FLOATING_POINT_REGISTERS[Instruction.rs2(instruction)];
    if (op == Op.FLW || op == Op.FLD || op == Op.FSW || op == Op.FSD) {
      final boolean isLoad = op == Op.FLW || op == Op.FLD;
      return "%s, %d(%s)"
          .formatted(
              isLoad ? FLOATING_POINT_REGISTERS[rd] : second,
              Instruction.immediate(instruction),
              first);
    }
    final String target = Op.writesInteger(op) ? REGISTERS[rd] : FLOATING_POINT_REGISTERS[rd];
    final String rounding = ROUNDING_MODES[Instruction.roundingMode(instruction)];
    return switch (Op.floatingPointOperands(op)) {
      case 1 -> "%s, %s%s".formatted(target, first, rounding);
      case 2 -> "%s, %s, %s%s".formatted(target, first, second, rounding);
      default ->
          "%s, %s, %s, %s%s"
              .formatted(
                  target,
                  first,
                  second,
                  FLOATING_POINT_REGISTERS[Instruction.rs3(instruction)],
                  rounding);
    };
  }
}
