package io.github.ghiloufibg.ymir.cpu;

import static java.lang.constant.ConstantDescs.CD_boolean;
import static java.lang.constant.ConstantDescs.CD_int;
import static java.lang.constant.ConstantDescs.CD_long;
import static java.lang.constant.ConstantDescs.CD_void;

import io.github.ghiloufibg.ymir.cpu.CodeRegion.Block;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.Label;
import java.lang.classfile.attribute.CodeAttribute;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * Writes the bytecode of one {@link CompiledCode#run} method. Guest registers live in local
 * variables, loaded at the start and stored at the single end, where every way out leads.
 *
 * <p>Each block first checks that all of it fits in the instruction limit, so that the method stops
 * at exactly the instruction where the interpreter would.
 */
final class CodeGenerator {
  private static final ClassDesc CONTEXT = desc(CompiledContext.class);
  private static final ClassDesc METHOD_HANDLE = ConstantDescs.CD_MethodHandle;
  private static final ClassDesc ARITHMETIC = desc(Arithmetic.class);
  private static final ClassDesc MATH = desc(Math.class);
  private static final MethodTypeDesc RUN =
      MethodTypeDesc.of(CD_long, CONTEXT, CD_long.arrayType(), CD_long, CD_long, CD_int);
  private static final MethodTypeDesc LOAD = MethodTypeDesc.of(CD_long, CONTEXT, CD_int, CD_long);
  private static final MethodTypeDesc STORE =
      MethodTypeDesc.of(CD_void, CONTEXT, CD_int, CD_long, CD_long);
  private static final MethodTypeDesc COMPUTE =
      MethodTypeDesc.of(CD_long, CONTEXT, CD_long, CD_long);
  private static final MethodTypeDesc TWO_LONGS = MethodTypeDesc.of(CD_long, CD_long, CD_long);
  private static final MethodTypeDesc TWO_INTS = MethodTypeDesc.of(CD_int, CD_int, CD_int);

  // Local variables. A long takes two.
  private static final int CONTEXT_VARIABLE = 1;
  private static final int REGISTERS = 2;
  private static final int PAGE = 3;
  private static final int LIMIT = 5;
  private static final int DATA_CONTEXT = 7;
  private static final int EXECUTED = 8;
  private static final int NEXT_PC = 10;
  private static final int JUMPED = 12;
  private static final int LOADED = 13;
  private static final int SECOND_INT = 15;
  private static final int FIRST_REGISTER = 16;

  /** A rarely used way out, written after the hot code. */
  private record Exit(Label label, int offset, int executed, boolean jumped) {}

  private final CodeRegion region;
  private final Map<Integer, Label> blockLabels = new HashMap<>();
  private final List<Exit> exits = new ArrayList<>();
  private final TreeSet<Integer> used = new TreeSet<>();
  private final TreeSet<Integer> written = new TreeSet<>();
  private CodeBuilder code;
  private Label end;

  private CodeGenerator(final CodeRegion region) {
    this.region = region;
  }

  /** Returns a class file for a class of this name. */
  static byte[] generate(final CodeRegion region, final ClassDesc name) {
    final CodeGenerator generator = new CodeGenerator(region);
    return ClassFile.of()
        .build(
            name,
            type ->
                type.withFlags(ClassFile.ACC_FINAL)
                    .withInterfaceSymbols(desc(CompiledCode.class))
                    .withMethodBody(
                        ConstantDescs.INIT_NAME,
                        ConstantDescs.MTD_void,
                        0,
                        body ->
                            body.aload(0)
                                .invokespecial(
                                    ConstantDescs.CD_Object,
                                    ConstantDescs.INIT_NAME,
                                    ConstantDescs.MTD_void)
                                .return_())
                    .withMethodBody("run", RUN, ClassFile.ACC_PUBLIC, generator::write));
  }

  /** The size of the method in bytes of bytecode. */
  static int methodLength(final byte[] classFile) {
    return ClassFile.of().parse(classFile).methods().stream()
        .filter(method -> method.methodName().equalsString("run"))
        .flatMap(method -> method.findAttribute(Attributes.code()).stream())
        .mapToInt(CodeAttribute::codeLength)
        .sum();
  }

  private static ClassDesc desc(final Class<?> type) {
    return type.describeConstable().orElseThrow();
  }

  private void write(final CodeBuilder builder) {
    code = builder;
    end = code.newLabel();
    region.blocks().keySet().forEach(start -> blockLabels.put(start, code.newLabel()));
    region.blocks().values().forEach(block -> block.instructions().forEach(this::noteRegisters));

    writeStart();
    int next = region.entry();
    for (final Map.Entry<Integer, Block> block : region.blocks().entrySet()) {
      if (next != block.getKey()) {
        jumpTo(next);
      }
      next = writeBlock(block.getKey(), block.getValue());
    }
    jumpTo(next);
    exits.forEach(this::writeExit);
    writeEnd();
  }

  private void noteRegisters(final long instruction) {
    final int op = Instruction.op(instruction);
    final boolean isFloatingPoint = Op.isFloatingPoint(op);
    if (!isFloatingPoint || Op.readsInteger(op)) {
      used.add(Instruction.rs1(instruction));
    }
    if (!isFloatingPoint) {
      used.add(Instruction.rs2(instruction));
    }
    final int target = Instruction.target(instruction);
    if (target != Instruction.DISCARD && (!isFloatingPoint || Op.writesInteger(op))) {
      written.add(target);
      used.add(target);
    }
  }

  private void writeStart() {
    code.lconst_0().lstore(EXECUTED);
    used.remove(0);
    for (final int register : used) {
      code.aload(REGISTERS).loadConstant(register).laload().lstore(variable(register));
    }
  }

  private void writeEnd() {
    code.labelBinding(end);
    for (final int register : written) {
      code.aload(REGISTERS).loadConstant(register).lload(variable(register)).lastore();
    }
    code.aload(CONTEXT_VARIABLE).lload(NEXT_PC).putfield(CONTEXT, "pc", CD_long);
    code.lload(EXECUTED).iconst_1().lshl().iload(JUMPED).i2l().lor().lreturn();
  }

  private void writeExit(final Exit exit) {
    code.labelBinding(exit.label());
    code.lload(PAGE).loadConstant((long) exit.offset()).ladd().lstore(NEXT_PC);
    addExecuted(exit.executed());
    code.loadConstant(exit.jumped() ? 1 : 0).istore(JUMPED);
    code.goto_(end);
  }

  private void addExecuted(final int count) {
    if (count > 0) {
      code.lload(EXECUTED).loadConstant((long) count).ladd().lstore(EXECUTED);
    }
  }

  private Label exit(final int offset, final int executed, final boolean jumped) {
    final Label label = code.newLabel();
    exits.add(new Exit(label, offset, executed, jumped));
    return label;
  }

  /** Where to go to continue at this offset, which may be outside the region or the page. */
  private Label destination(final long offset) {
    final Label block = blockLabels.get((int) offset);
    return block != null ? block : exit((int) offset, 0, true);
  }

  /** A negative offset means that nothing gets here. */
  private void jumpTo(final int offset) {
    if (offset >= 0) {
      code.goto_(destination(offset));
    }
  }

  /** Returns the offset where execution continues, or a negative number if it does not. */
  private int writeBlock(final int start, final Block block) {
    final int length = block.instructions().size();
    code.labelBinding(blockLabels.get(start));
    code.lload(EXECUTED).loadConstant((long) length).ladd().lload(LIMIT).lcmp();
    code.ifgt(exit(start, 0, false));

    int offset = start;
    for (int i = 0; i < length - 1; i++) {
      final long instruction = block.instructions().get(i);
      writeSimple(instruction, offset, i);
      offset += Instruction.length(instruction);
    }
    return writeLast(block, offset);
  }

  private int writeLast(final Block block, final int offset) {
    final int length = block.instructions().size();
    final long instruction = block.instructions().getLast();
    final int op = Instruction.op(instruction);
    final int target = (int) (offset + Instruction.immediate(instruction));
    if (op == Op.JALR) {
      loadRegister(Instruction.rs1(instruction));
      code.loadConstant(Instruction.immediate(instruction)).ladd();
      code.loadConstant(~1L).land().lstore(NEXT_PC);
      writeLink(instruction, block.end());
      addExecuted(length);
      code.iconst_1().istore(JUMPED).goto_(end);
      return -1;
    }
    if (op == Op.JAL) {
      writeLink(instruction, block.end());
      addExecuted(length);
      return blockLabels.containsKey(target) ? target : leave(target);
    }
    if (CodeRegion.isBranch(op)) {
      addExecuted(length);
      writeBranch(instruction, destination(target));
      return block.end();
    }
    writeSimple(instruction, offset, length - 1);
    addExecuted(length);
    if (!block.complete()) {
      code.goto_(exit(block.end(), 0, false));
      return -1;
    }
    return block.end();
  }

  private int leave(final int target) {
    code.goto_(exit(target, 0, true));
    return -1;
  }

  private void writeLink(final long instruction, final int returnOffset) {
    if (Instruction.target(instruction) != Instruction.DISCARD) {
      code.lload(PAGE).loadConstant((long) returnOffset).ladd();
      storeTarget(instruction);
    }
  }

  private void writeBranch(final long instruction, final Label target) {
    final int op = Instruction.op(instruction);
    loadOperands(instruction);
    if (op == Op.BLTU || op == Op.BGEU) {
      compareUnsigned();
    } else {
      code.lcmp();
    }
    switch (op) {
      case Op.BEQ -> code.ifeq(target);
      case Op.BNE -> code.ifne(target);
      case Op.BLT, Op.BLTU -> code.iflt(target);
      default -> code.ifge(target);
    }
  }

  /** Writes an instruction that does not jump. Before it, so many of its block have executed. */
  private void writeSimple(final long instruction, final int offset, final int executed) {
    final int op = Instruction.op(instruction);
    if (op == Op.FENCE || op == Op.FENCE_I) {
      return;
    }
    if (Op.isFloatingPoint(op)) {
      writeFloatingPoint(instruction, exit(offset, executed, false));
      return;
    }
    if (op >= Op.LB && op <= Op.LWU) {
      writeLoad(instruction, exit(offset, executed, false));
      return;
    }
    if (op >= Op.SB && op <= Op.SD) {
      writeStore(instruction, exit(offset, executed, false));
      return;
    }
    if (Instruction.target(instruction) == Instruction.DISCARD) {
      return;
    }
    if (op == Op.LUI) {
      code.loadConstant(Instruction.immediate(instruction));
    } else if (op == Op.AUIPC) {
      code.lload(PAGE).loadConstant(offset + Instruction.immediate(instruction)).ladd();
    } else if (op <= Op.SRAIW) {
      loadRegister(Instruction.rs1(instruction));
      code.loadConstant(Instruction.immediate(instruction));
      writeOperation(withRegister(op));
    } else {
      loadOperands(instruction);
      writeOperation(op);
    }
    storeTarget(instruction);
  }

  private void writeLoad(final long instruction, final Label miss) {
    code.aload(CONTEXT_VARIABLE).getfield(CONTEXT, accessor(instruction), METHOD_HANDLE);
    code.aload(CONTEXT_VARIABLE).iload(DATA_CONTEXT);
    loadAddress(instruction);
    code.invokevirtual(METHOD_HANDLE, "invokeExact", LOAD);
    if (Instruction.target(instruction) == Instruction.DISCARD) {
      code.pop2();
      leaveOnMiss(miss);
    } else {
      code.lstore(LOADED);
      leaveOnMiss(miss);
      code.lload(LOADED);
      storeTarget(instruction);
    }
  }

  private void writeFloatingPoint(final long instruction, final Label miss) {
    final int op = Instruction.op(instruction);
    if (op <= Op.FSD) {
      final boolean isLoad = op == Op.FLW || op == Op.FLD;
      code.aload(CONTEXT_VARIABLE).getfield(CONTEXT, accessor(instruction), METHOD_HANDLE);
      code.aload(CONTEXT_VARIABLE).iload(DATA_CONTEXT);
      loadAddress(instruction);
      code.loadConstant(
          (long) (isLoad ? Instruction.rd(instruction) : Instruction.rs2(instruction)));
      code.invokevirtual(METHOD_HANDLE, "invokeExact", STORE);
      leaveOnMiss(miss);
      return;
    }
    code.aload(CONTEXT_VARIABLE).getfield(CONTEXT, "compute", METHOD_HANDLE);
    code.aload(CONTEXT_VARIABLE).loadConstant(instruction);
    loadRegister(Op.readsInteger(op) ? Instruction.rs1(instruction) : 0);
    code.invokevirtual(METHOD_HANDLE, "invokeExact", COMPUTE);
    code.lstore(LOADED);
    leaveOnMiss(miss);
    if (Op.writesInteger(op) && Instruction.target(instruction) != Instruction.DISCARD) {
      code.lload(LOADED);
      storeTarget(instruction);
    }
  }

  private void writeStore(final long instruction, final Label miss) {
    code.aload(CONTEXT_VARIABLE).getfield(CONTEXT, accessor(instruction), METHOD_HANDLE);
    code.aload(CONTEXT_VARIABLE).iload(DATA_CONTEXT);
    loadAddress(instruction);
    loadRegister(Instruction.rs2(instruction));
    code.invokevirtual(METHOD_HANDLE, "invokeExact", STORE);
    leaveOnMiss(miss);
  }

  /** The field of the context named like the instruction. */
  private static String accessor(final long instruction) {
    return Op.name(Instruction.op(instruction));
  }

  private void leaveOnMiss(final Label miss) {
    code.aload(CONTEXT_VARIABLE).getfield(CONTEXT, "missed", CD_boolean).ifne(miss);
  }

  private void loadAddress(final long instruction) {
    loadRegister(Instruction.rs1(instruction));
    code.loadConstant(Instruction.immediate(instruction)).ladd();
  }

  private void loadOperands(final long instruction) {
    loadRegister(Instruction.rs1(instruction));
    loadRegister(Instruction.rs2(instruction));
  }

  /** Replaces two longs on the stack by the result. */
  private void writeOperation(final int op) {
    switch (op) {
      case Op.ADD -> code.ladd();
      case Op.SUB -> code.lsub();
      case Op.SLL -> code.l2i().lshl();
      case Op.SRL -> code.l2i().lushr();
      case Op.SRA -> code.l2i().lshr();
      case Op.SLT -> {
        code.lcmp();
        signToFlag();
      }
      case Op.SLTU -> {
        compareUnsigned();
        signToFlag();
      }
      case Op.XOR -> code.lxor();
      case Op.OR -> code.lor();
      case Op.AND -> code.land();
      case Op.ADDW -> code.ladd().l2i().i2l();
      case Op.SUBW -> code.lsub().l2i().i2l();
      case Op.SLLW -> toInts().ishl().i2l();
      case Op.SRLW -> toInts().iushr().i2l();
      case Op.SRAW -> toInts().ishr().i2l();
      case Op.MUL -> code.lmul();
      case Op.MULW -> code.lmul().l2i().i2l();
      case Op.MULH -> code.invokestatic(MATH, "multiplyHigh", TWO_LONGS);
      case Op.MULHU -> code.invokestatic(MATH, "unsignedMultiplyHigh", TWO_LONGS);
      case Op.MULHSU -> code.invokestatic(ARITHMETIC, "multiplyHighSignedUnsigned", TWO_LONGS);
      case Op.DIV -> code.invokestatic(ARITHMETIC, "divide", TWO_LONGS);
      case Op.DIVU -> code.invokestatic(ARITHMETIC, "divideUnsigned", TWO_LONGS);
      case Op.REM -> code.invokestatic(ARITHMETIC, "remainder", TWO_LONGS);
      case Op.REMU -> code.invokestatic(ARITHMETIC, "remainderUnsigned", TWO_LONGS);
      case Op.DIVW -> toInts().invokestatic(ARITHMETIC, "divide", TWO_INTS).i2l();
      case Op.DIVUW -> toInts().invokestatic(ARITHMETIC, "divideUnsigned", TWO_INTS).i2l();
      case Op.REMW -> toInts().invokestatic(ARITHMETIC, "remainder", TWO_INTS).i2l();
      case Op.REMUW -> toInts().invokestatic(ARITHMETIC, "remainderUnsigned", TWO_INTS).i2l();
      default -> throw new IllegalArgumentException("Not an operation: " + Op.name(op));
    }
  }

  /** The operation that takes a register where this one takes an immediate. */
  private static int withRegister(final int op) {
    return switch (op) {
      case Op.ADDI -> Op.ADD;
      case Op.SLTI -> Op.SLT;
      case Op.SLTIU -> Op.SLTU;
      case Op.XORI -> Op.XOR;
      case Op.ORI -> Op.OR;
      case Op.ANDI -> Op.AND;
      case Op.SLLI -> Op.SLL;
      case Op.SRLI -> Op.SRL;
      case Op.SRAI -> Op.SRA;
      case Op.ADDIW -> Op.ADDW;
      case Op.SLLIW -> Op.SLLW;
      case Op.SRLIW -> Op.SRLW;
      case Op.SRAIW -> Op.SRAW;
      default -> throw new IllegalArgumentException("Not an immediate operation: " + Op.name(op));
    };
  }

  private void compareUnsigned() {
    code.invokestatic(
        ConstantDescs.CD_Long, "compareUnsigned", MethodTypeDesc.of(CD_int, CD_long, CD_long));
  }

  /** Turns the result of a comparison into 1 if it was "less", else 0. */
  private void signToFlag() {
    code.bipush(31).iushr().i2l();
  }

  private CodeBuilder toInts() {
    return code.l2i().istore(SECOND_INT).l2i().iload(SECOND_INT);
  }

  private void loadRegister(final int register) {
    if (register == 0) {
      code.lconst_0();
    } else {
      code.lload(variable(register));
    }
  }

  private void storeTarget(final long instruction) {
    code.lstore(variable(Instruction.target(instruction)));
  }

  private static int variable(final int register) {
    return FIRST_REGISTER + 2 * register;
  }
}
