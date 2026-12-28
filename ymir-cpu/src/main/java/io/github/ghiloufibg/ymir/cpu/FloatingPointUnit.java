package io.github.ghiloufibg.ymir.cpu;

import io.github.ghiloufibg.ymir.core.StateTransfer;
import io.github.ghiloufibg.ymir.cpu.SoftFloat.Format;

/**
 * The floating-point registers and the instructions of the F and D extensions, apart from their
 * access to memory. A single precision number in a register has all upper bits set, and anything
 * else counts as NaN when read as one (unprivileged specification, "NaN Boxing of Narrower
 * Values").
 */
final class FloatingPointUnit {
  private static final long BOX = 0xFFFF_FFFF_0000_0000L;
  private static final int DYNAMIC = 7;

  private final ControlRegisters control;
  private final SoftFloat arithmetic;
  private final long[] registers = new long[32];

  FloatingPointUnit(final ControlRegisters control) {
    this.control = control;
    this.arithmetic = control.arithmetic();
  }

  void transfer(final StateTransfer state) {
    state.values(registers);
  }

  long register(final int number) {
    return registers[number];
  }

  void setRegister(final int number, final long value) {
    registers[number] = value;
    control.markFloatingPointDirty();
  }

  void setSingle(final int number, final long value) {
    setRegister(number, value | BOX);
  }

  boolean isOn() {
    return control.isFloatingPointOn();
  }

  /** Whether the instruction is legal now: floating point is on, and so is its rounding mode. */
  boolean allows(final long instruction) {
    final boolean accessesMemory = Instruction.op(instruction) <= Op.FSD;
    return isOn()
        && (accessesMemory || roundingMode(instruction) <= SoftFloat.NEAREST_MAX_MAGNITUDE);
  }

  private int roundingMode(final long instruction) {
    final int mode = Instruction.roundingMode(instruction);
    return mode == DYNAMIC ? control.roundingMode() : mode;
  }

  /**
   * Executes an instruction that is allowed and does not access memory.
   *
   * @param integer the integer register rs1
   * @return what to write to the integer register rd, if the instruction has one
   */
  long execute(final long instruction, final long integer) {
    final int op = Instruction.op(instruction);
    if (Op.writesInteger(op)) {
      final long result = toInteger(instruction, op);
      if (arithmetic.takeRaised()) {
        control.markFloatingPointDirty();
      }
      return result;
    }
    final int rd = Instruction.rd(instruction);
    if (op == Op.FCVT_S_D) {
      final long value = registers[Instruction.rs1(instruction)];
      setSingle(
          rd, arithmetic.convert(Format.DOUBLE, Format.SINGLE, value, roundingMode(instruction)));
    } else if (op == Op.FCVT_D_S) {
      final long value = single(Instruction.rs1(instruction));
      setRegister(
          rd, arithmetic.convert(Format.SINGLE, Format.DOUBLE, value, roundingMode(instruction)));
    } else if (op >= Op.FMADD_D) {
      setRegister(rd, compute(Format.DOUBLE, instruction, op - Op.TO_DOUBLE, integer));
    } else {
      setSingle(rd, compute(Format.SINGLE, instruction, op, integer));
    }
    return 0;
  }

  private long operand(final Format format, final int number) {
    return format == Format.DOUBLE ? registers[number] : single(number);
  }

  private long single(final int number) {
    final long value = registers[number];
    return (value & BOX) == BOX ? value & ~BOX : Format.SINGLE.nan();
  }

  /**
   * @param op the single precision operation, whatever the format
   */
  private long compute(
      final Format format, final long instruction, final int op, final long integer) {
    final long a = operand(format, Instruction.rs1(instruction));
    final long b = operand(format, Instruction.rs2(instruction));
    final int rounding = roundingMode(instruction);
    final long sign = format.signBit();
    return switch (op) {
      case Op.FADD_S -> arithmetic.add(format, a, b, rounding);
      case Op.FSUB_S -> arithmetic.subtract(format, a, b, rounding);
      case Op.FMUL_S -> arithmetic.multiply(format, a, b, rounding);
      case Op.FDIV_S -> arithmetic.divide(format, a, b, rounding);
      case Op.FSQRT_S -> arithmetic.squareRoot(format, a, rounding);
      case Op.FMADD_S, Op.FMSUB_S, Op.FNMSUB_S, Op.FNMADD_S -> {
        final long c = operand(format, Instruction.rs3(instruction));
        final boolean negatesProduct = op == Op.FNMSUB_S || op == Op.FNMADD_S;
        final boolean negatesSummand = op == Op.FMSUB_S || op == Op.FNMADD_S;
        yield arithmetic.multiplyAdd(
            format, negatesProduct ? a ^ sign : a, b, negatesSummand ? c ^ sign : c, rounding);
      }
      case Op.FSGNJ_S -> a & ~sign | b & sign;
      case Op.FSGNJN_S -> a & ~sign | ~b & sign;
      case Op.FSGNJX_S -> a ^ b & sign;
      case Op.FMIN_S -> arithmetic.minimum(format, a, b);
      case Op.FMAX_S -> arithmetic.maximum(format, a, b);
      case Op.FCVT_S_W -> arithmetic.fromLong(format, (int) integer, rounding);
      case Op.FCVT_S_WU -> arithmetic.fromUnsignedLong(format, integer & 0xFFFF_FFFFL, rounding);
      case Op.FCVT_S_L -> arithmetic.fromLong(format, integer, rounding);
      case Op.FCVT_S_LU -> arithmetic.fromUnsignedLong(format, integer, rounding);
      case Op.FMV_W_X -> integer;
      default -> throw new IllegalArgumentException("Not a computation: " + Op.name(op));
    };
  }

  private long toInteger(final long instruction, final int anyOp) {
    final boolean isDouble = anyOp >= Op.FCVT_W_D;
    final Format format = isDouble ? Format.DOUBLE : Format.SINGLE;
    final int op = isDouble ? anyOp - (Op.FCVT_W_D - Op.FCVT_W_S) : anyOp;
    if (op == Op.FMV_X_W) {
      final long value = registers[Instruction.rs1(instruction)];
      return isDouble ? value : (int) value;
    }
    final long a = operand(format, Instruction.rs1(instruction));
    final long b = operand(format, Instruction.rs2(instruction));
    final int rounding = roundingMode(instruction);
    return switch (op) {
      case Op.FCVT_W_S -> arithmetic.toInt(format, a, rounding);
      case Op.FCVT_WU_S -> arithmetic.toUnsignedInt(format, a, rounding);
      case Op.FCVT_L_S -> arithmetic.toLong(format, a, rounding);
      case Op.FCVT_LU_S -> arithmetic.toUnsignedLong(format, a, rounding);
      case Op.FEQ_S -> arithmetic.isEqual(format, a, b) ? 1 : 0;
      case Op.FLT_S -> arithmetic.isLess(format, a, b) ? 1 : 0;
      case Op.FLE_S -> arithmetic.isLessOrEqual(format, a, b) ? 1 : 0;
      case Op.FCLASS_S -> SoftFloat.classify(format, a);
      default -> throw new IllegalArgumentException("Not a computation: " + Op.name(op));
    };
  }
}
