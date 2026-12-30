package io.github.ghiloufibg.ymir.cpu;

import io.github.ghiloufibg.ymir.core.Bus;
import io.github.ghiloufibg.ymir.core.StateTransfer;
import io.github.ghiloufibg.ymir.memory.Ram;
import io.github.ghiloufibg.ymir.mmu.Access;
import io.github.ghiloufibg.ymir.mmu.AddressTranslator;
import java.util.function.LongSupplier;

/**
 * One RV64IMAFDC core. This class is the reference interpreter: one instruction at a time, every
 * case handled, no shortcuts.
 *
 * <p>A guest fault never throws. The failing operation records a trap, and {@link #step} enters it
 * once the operation returns.
 */
public final class Hart {
  private static final long NO_RESERVATION = -1;

  private final int id;
  private final Bus bus;
  private final Ram ram;
  private final LongSupplier time;
  private final AddressTranslator translator;
  private final ControlRegisters control;
  private final long[] registers = new long[Instruction.DISCARD + 1];
  private final FloatingPointUnit floatingPoint;
  private final MemoryAccess access = new MemoryAccess();

  /** Shared by all harts, since it depends only on the content of RAM. Null if disabled. */
  private final Compiler compiler;

  /** Null if disabled. */
  private final FastInterpreter fastInterpreter;

  private long pc;
  private long nextPc;
  private int raw;
  private int trapCause = Trap.NONE;
  private long trapValue;
  private long reservation = NO_RESERVATION;
  private boolean waiting;
  private boolean attentionNeeded;
  private boolean paused;
  private ExecutionListener listener;

  public Hart(
      final Bus bus,
      final Ram ram,
      final AddressTranslator translator,
      final LongSupplier time,
      final long resetAddress,
      final Engine engine) {
    this(
        0,
        bus,
        ram,
        translator,
        time,
        resetAddress,
        compiler(engine, ram),
        engine != Engine.REFERENCE);
  }

  /** Another hart of the same machine, in the state that the first one has after a reset. */
  public Hart(final Hart first, final int id, final AddressTranslator translator) {
    this(
        id,
        first.bus,
        first.ram,
        translator,
        first.time,
        first.pc,
        first.compiler,
        first.fastInterpreter != null);
  }

  private Hart(
      final int id,
      final Bus bus,
      final Ram ram,
      final AddressTranslator translator,
      final LongSupplier time,
      final long resetAddress,
      final Compiler compiler,
      final boolean isFast) {
    this.id = id;
    this.bus = bus;
    this.ram = ram;
    this.translator = translator;
    this.time = time;
    this.control = new ControlRegisters(id, translator, time);
    this.floatingPoint = new FloatingPointUnit(control);
    this.pc = resetAddress;
    this.compiler = compiler;
    this.fastInterpreter =
        isFast ? new FastInterpreter(this, registers, floatingPoint, ram, compiler) : null;
  }

  private static Compiler compiler(final Engine engine, final Ram ram) {
    return switch (engine) {
      case COMPILER -> Compiler.inBackground(ram);
      case EAGER_COMPILER -> Compiler.eager(ram);
      default -> null;
    };
  }

  /**
   * Saves or restores everything that execution depends on, between two steps. Decoded and compiled
   * code is not part of it, because it follows from the content of RAM.
   */
  public void transfer(final StateTransfer state) {
    state.values(registers);
    pc = state.value(pc);
    reservation = state.value(reservation);
    waiting = state.value(waiting);
    control.transfer(state);
    floatingPoint.transfer(state);
    translator.transfer(state);
  }

  public int id() {
    return id;
  }

  public ControlRegisters control() {
    return control;
  }

  public AddressTranslator translator() {
    return translator;
  }

  public long pc() {
    return pc;
  }

  public void setPc(final long value) {
    pc = value;
  }

  public long register(final int number) {
    return registers[number];
  }

  public void setRegister(final int number, final long value) {
    registers[number == 0 ? Instruction.DISCARD : number] = value;
  }

  /** The bits of a floating-point register. */
  public long floatingPointRegister(final int number) {
    return floatingPoint.register(number);
  }

  public void setFloatingPointRegister(final int number, final long value) {
    floatingPoint.setRegister(number, value);
  }

  /** Pass null to stop listening. */
  public void setListener(final ExecutionListener newListener) {
    listener = newListener;
  }

  /** Whether the hart is stopped by WFI. */
  public boolean isWaiting() {
    return waiting;
  }

  public void resume() {
    waiting = false;
  }

  /** Makes {@link #run} return early, because a device may have changed an interrupt. */
  public void requestAttention() {
    attentionNeeded = true;
  }

  /** Whether the hart has executed PAUSE since the last call, and so waits for another one. */
  public boolean takePause() {
    final boolean result = paused;
    paused = false;
    return result;
  }

  /** Must be called before another hart runs, which may write to the reserved address. */
  public void cancelReservation() {
    reservation = NO_RESERVATION;
  }

  boolean needsAttention() {
    return attentionNeeded;
  }

  /** Runs until the cycle count reaches the limit, or a device or WFI needs the machine. */
  public void run(final long cycleLimit) {
    attentionNeeded = false;
    if (fastInterpreter != null && listener == null) {
      fastInterpreter.run(cycleLimit);
      return;
    }
    while (!attentionNeeded && control.cycles() < cycleLimit) {
      step();
    }
  }

  /** Takes a pending interrupt, or executes one instruction. */
  public void step() {
    if (takeInterrupt()) {
      return;
    }
    final int privilege = control.privilege();
    final long address = pc;
    final long instruction = fetch();
    access.clear();
    if (trapCause == Trap.NONE) {
      nextPc = address + Instruction.length(instruction);
      execute(instruction);
    }
    if (trapCause != Trap.NONE) {
      enterException(address);
      control.setCounters(control.cycles() + 1, control.retired());
      return;
    }
    pc = nextPc;
    control.setCounters(control.cycles() + 1, control.retired() + 1);
    if (listener != null) {
      listener.retired(privilege, address, raw, instruction, access);
    }
  }

  private boolean takeInterrupt() {
    final int interrupt = control.interruptToTake();
    if (interrupt == Trap.NONE) {
      return false;
    }
    final long interrupted = pc;
    pc = control.enterTrap(interrupt, true, interrupted, 0);
    if (listener != null) {
      listener.trapped(interrupt, true, interrupted, 0);
    }
    return true;
  }

  private void enterException(final long address) {
    final int cause = trapCause;
    trapCause = Trap.NONE;
    pc = control.enterTrap(cause, false, address, trapValue);
    if (listener != null) {
      listener.trapped(cause, false, address, trapValue);
    }
  }

  private void raise(final int cause, final long value) {
    trapCause = cause;
    trapValue = value;
  }

  private void raiseIllegal() {
    raise(
        Trap.ILLEGAL_INSTRUCTION,
        Decoder.isCompressed(raw) ? raw & 0xFFFF : Integer.toUnsignedLong(raw));
  }

  private long fetch() {
    final int low = fetchHalf(pc);
    if (trapCause != Trap.NONE) {
      return 0;
    }
    raw = low;
    if (!Decoder.isCompressed(low)) {
      raw |= fetchHalf(pc + 2) << 16;
    }
    return Decoder.decode(raw);
  }

  private int fetchHalf(final long address) {
    final long physical = translator.translate(Access.EXECUTE, control.fetchContext(), address, 2);
    if (physical == AddressTranslator.PAGE_FAULT) {
      raise(Trap.INSTRUCTION_PAGE_FAULT, address);
      return 0;
    }
    if (physical < 0 || !bus.isAccessible(physical, 2)) {
      raise(Trap.INSTRUCTION_ACCESS_FAULT, address);
      return 0;
    }
    return (int) bus.read(physical, 2);
  }

  private void execute(final long instruction) {
    final long[] x = registers;
    final int rd = Instruction.target(instruction);
    final long a = x[Instruction.rs1(instruction)];
    final long b = x[Instruction.rs2(instruction)];
    final long immediate = Instruction.immediate(instruction);
    switch (Instruction.op(instruction)) {
      case Op.LUI -> x[rd] = immediate;
      case Op.AUIPC -> x[rd] = pc + immediate;
      case Op.JAL -> {
        x[rd] = nextPc;
        nextPc = pc + immediate;
      }
      case Op.JALR -> {
        x[rd] = nextPc;
        nextPc = a + immediate & ~1L;
      }
      case Op.BEQ -> branch(a == b, immediate);
      case Op.BNE -> branch(a != b, immediate);
      case Op.BLT -> branch(a < b, immediate);
      case Op.BGE -> branch(a >= b, immediate);
      case Op.BLTU -> branch(Long.compareUnsigned(a, b) < 0, immediate);
      case Op.BGEU -> branch(Long.compareUnsigned(a, b) >= 0, immediate);

      case Op.LB -> load(rd, a + immediate, 1, 56);
      case Op.LH -> load(rd, a + immediate, 2, 48);
      case Op.LW -> load(rd, a + immediate, 4, 32);
      case Op.LD, Op.LBU, Op.LHU, Op.LWU ->
          load(rd, a + immediate, unsignedLoadSize(instruction), 0);
      case Op.SB -> store(a + immediate, 1, b);
      case Op.SH -> store(a + immediate, 2, b);
      case Op.SW -> store(a + immediate, 4, b);
      case Op.SD -> store(a + immediate, 8, b);

      case Op.ADDI -> x[rd] = a + immediate;
      case Op.SLTI -> x[rd] = a < immediate ? 1 : 0;
      case Op.SLTIU -> x[rd] = Long.compareUnsigned(a, immediate) < 0 ? 1 : 0;
      case Op.XORI -> x[rd] = a ^ immediate;
      case Op.ORI -> x[rd] = a | immediate;
      case Op.ANDI -> x[rd] = a & immediate;
      case Op.SLLI -> x[rd] = a << immediate;
      case Op.SRLI -> x[rd] = a >>> immediate;
      case Op.SRAI -> x[rd] = a >> immediate;
      case Op.ADDIW -> x[rd] = (int) (a + immediate);
      case Op.SLLIW -> x[rd] = (int) a << immediate;
      case Op.SRLIW -> x[rd] = (int) a >>> immediate;
      case Op.SRAIW -> x[rd] = (int) a >> immediate;

      case Op.ADD -> x[rd] = a + b;
      case Op.SUB -> x[rd] = a - b;
      case Op.SLL -> x[rd] = a << b;
      case Op.SLT -> x[rd] = a < b ? 1 : 0;
      case Op.SLTU -> x[rd] = Long.compareUnsigned(a, b) < 0 ? 1 : 0;
      case Op.XOR -> x[rd] = a ^ b;
      case Op.SRL -> x[rd] = a >>> b;
      case Op.SRA -> x[rd] = a >> b;
      case Op.OR -> x[rd] = a | b;
      case Op.AND -> x[rd] = a & b;
      case Op.ADDW -> x[rd] = (int) (a + b);
      case Op.SUBW -> x[rd] = (int) (a - b);
      case Op.SLLW -> x[rd] = (int) a << (int) b;
      case Op.SRLW -> x[rd] = (int) a >>> (int) b;
      case Op.SRAW -> x[rd] = (int) a >> (int) b;

      case Op.MUL -> x[rd] = a * b;
      case Op.MULH -> x[rd] = Math.multiplyHigh(a, b);
      case Op.MULHSU -> x[rd] = Arithmetic.multiplyHighSignedUnsigned(a, b);
      case Op.MULHU -> x[rd] = Math.unsignedMultiplyHigh(a, b);
      case Op.DIV -> x[rd] = Arithmetic.divide(a, b);
      case Op.DIVU -> x[rd] = Arithmetic.divideUnsigned(a, b);
      case Op.REM -> x[rd] = Arithmetic.remainder(a, b);
      case Op.REMU -> x[rd] = Arithmetic.remainderUnsigned(a, b);
      case Op.MULW -> x[rd] = (int) (a * b);
      case Op.DIVW -> x[rd] = Arithmetic.divide((int) a, (int) b);
      case Op.DIVUW -> x[rd] = Arithmetic.divideUnsigned((int) a, (int) b);
      case Op.REMW -> x[rd] = Arithmetic.remainder((int) a, (int) b);
      case Op.REMUW -> x[rd] = Arithmetic.remainderUnsigned((int) a, (int) b);

      case Op.FENCE, Op.FENCE_I -> {
        // Harts take turns, and there is no instruction cache: memory is always coherent.
      }
      case Op.PAUSE -> {
        paused = true;
        attentionNeeded = true;
      }
      case Op.CSRRW, Op.CSRRS, Op.CSRRC, Op.CSRRWI, Op.CSRRSI, Op.CSRRCI ->
          accessControlRegister(instruction, a);
      case Op.ECALL -> raise(Trap.ENVIRONMENT_CALL + control.privilege(), 0);
      case Op.EBREAK -> raise(Trap.BREAKPOINT, pc);
      case Op.MRET, Op.SRET, Op.WFI, Op.SFENCE_VMA -> privileged(instruction, a);
      case Op.ILLEGAL -> raiseIllegal();
      default -> {
        if (Op.isFloatingPoint(Instruction.op(instruction))) {
          floatingPoint(instruction, a, a + immediate);
        } else {
          atomic(instruction, a, b);
        }
      }
    }
  }

  private void floatingPoint(final long instruction, final long integer, final long address) {
    final int op = Instruction.op(instruction);
    if (!floatingPoint.allows(instruction)) {
      raiseIllegal();
      return;
    }
    switch (op) {
      case Op.FLW, Op.FLD -> {
        final long value = readMemory(address, op == Op.FLW ? 4 : 8);
        if (trapCause != Trap.NONE) {
          return;
        }
        if (op == Op.FLW) {
          floatingPoint.setSingle(Instruction.rd(instruction), value);
        } else {
          floatingPoint.setRegister(Instruction.rd(instruction), value);
        }
      }
      case Op.FSW, Op.FSD ->
          store(
              address, op == Op.FSW ? 4 : 8, floatingPoint.register(Instruction.rs2(instruction)));
      default -> {
        final long result = floatingPoint.execute(instruction, integer);
        if (Op.writesInteger(op)) {
          registers[Instruction.target(instruction)] = result;
        }
      }
    }
  }

  private void branch(final boolean taken, final long offset) {
    if (taken) {
      nextPc = pc + offset;
    }
  }

  private static int unsignedLoadSize(final long instruction) {
    return switch (Instruction.op(instruction)) {
      case Op.LBU -> 1;
      case Op.LHU -> 2;
      case Op.LWU -> 4;
      default -> 8;
    };
  }

  private void load(final int rd, final long address, final int size, final int signShift) {
    final long value = readMemory(address, size);
    if (trapCause == Trap.NONE) {
      registers[rd] = value << signShift >> signShift;
    }
  }

  private long readMemory(final long address, final int size) {
    if ((address & 0xFFF) > 4096 - size) {
      return readAcrossPages(address, size);
    }
    final long physical = translateData(Access.READ, address, size, address);
    if (trapCause != Trap.NONE) {
      return 0;
    }
    access.load(address);
    return readPhysical(physical, size);
  }

  private long readAcrossPages(final long address, final int size) {
    final int lowSize = 4096 - (int) (address & 0xFFF);
    final long low = translateData(Access.READ, address, 1, address);
    if (trapCause != Trap.NONE) {
      return 0;
    }
    final long high = translateData(Access.READ, address + lowSize, 1, address + lowSize);
    if (trapCause != Trap.NONE) {
      return 0;
    }
    long value = 0;
    for (int i = 0; i < size; i++) {
      final long physical = i < lowSize ? low + i : high + (i - lowSize);
      value |= bus.read(physical, 1) << (8 * i);
    }
    access.load(address);
    return value;
  }

  private void store(final long address, final int size, final long value) {
    if ((address & 0xFFF) > 4096 - size) {
      storeAcrossPages(address, size, value);
      return;
    }
    final long physical = translateData(Access.WRITE, address, size, address);
    if (trapCause == Trap.NONE) {
      access.store(address, size, value);
      writePhysical(physical, size, value);
    }
  }

  /** Both pages are checked before anything is written, so that the trap is precise. */
  private void storeAcrossPages(final long address, final int size, final long value) {
    final int lowSize = 4096 - (int) (address & 0xFFF);
    final long low = translateData(Access.WRITE, address, 1, address);
    if (trapCause != Trap.NONE) {
      return;
    }
    final long high = translateData(Access.WRITE, address + lowSize, 1, address + lowSize);
    if (trapCause != Trap.NONE) {
      return;
    }
    for (int i = 0; i < size; i++) {
      final long physical = i < lowSize ? low + i : high + (i - lowSize);
      bus.write(physical, 1, value >>> (8 * i));
    }
    access.store(address, size, value);
  }

  private long translateData(
      final int kind, final long address, final int size, final long faultAddress) {
    final long physical = translator.translate(kind, control.dataContext(), address, size);
    final boolean isStore = kind == Access.WRITE;
    if (physical == AddressTranslator.PAGE_FAULT) {
      raise(isStore ? Trap.STORE_PAGE_FAULT : Trap.LOAD_PAGE_FAULT, faultAddress);
    } else if (physical < 0 || !bus.isAccessible(physical, size)) {
      raise(isStore ? Trap.STORE_ACCESS_FAULT : Trap.LOAD_ACCESS_FAULT, faultAddress);
    }
    return physical;
  }

  private long readPhysical(final long physical, final int size) {
    return bus.read(physical, size);
  }

  private void writePhysical(final long physical, final int size, final long value) {
    bus.write(physical, size, value);
  }

  private void accessControlRegister(final long instruction, final long registerOperand) {
    final int op = Instruction.op(instruction);
    final int source = Instruction.rs1(instruction);
    final int number = (int) Instruction.immediate(instruction);
    final boolean replaces = op == Op.CSRRW || op == Op.CSRRWI;
    // Setting or clearing with x0 (or zero) is defined not to write at all.
    final boolean writes = replaces || source != 0;
    if (!control.isAccessible(number, writes)) {
      raiseIllegal();
      return;
    }
    final long operand = op >= Op.CSRRWI ? source : registerOperand;
    final long old = control.read(number);
    if (writes) {
      final long value =
          switch (op) {
            case Op.CSRRW, Op.CSRRWI -> operand;
            case Op.CSRRS, Op.CSRRSI -> control.readForUpdate(number) | operand;
            default -> control.readForUpdate(number) & ~operand;
          };
      control.write(number, value);
    }
    registers[Instruction.target(instruction)] = old;
  }

  private void privileged(final long instruction, final long address) {
    final int op = Instruction.op(instruction);
    final boolean allowed =
        switch (op) {
          case Op.MRET -> control.allowsMret();
          case Op.SRET -> control.allowsSret();
          case Op.WFI -> control.allowsWfi();
          default -> control.allowsSfence();
        };
    if (!allowed) {
      raiseIllegal();
      return;
    }
    switch (op) {
      case Op.MRET -> nextPc = control.returnFromMachine();
      case Op.SRET -> nextPc = control.returnFromSupervisor();
      case Op.WFI -> {
        waiting = !control.hasPendingInterrupt();
        attentionNeeded |= waiting;
      }
      default -> {
        if (Instruction.rs1(instruction) == 0) {
          translator.tlb().flush();
        } else {
          translator.flushAddress(address);
        }
      }
    }
  }

  private void atomic(final long instruction, final long address, final long operand) {
    final int op = Instruction.op(instruction);
    final boolean isDouble = op >= Op.LR_D;
    final int size = isDouble ? 8 : 4;
    final int wordOp = isDouble ? op - (Op.LR_D - Op.LR_W) : op;
    final boolean isLoad = wordOp == Op.LR_W;
    if ((address & (size - 1)) != 0) {
      raise(isLoad ? Trap.LOAD_MISALIGNED : Trap.STORE_MISALIGNED, address);
      return;
    }
    final long physical =
        translateData(isLoad ? Access.READ : Access.WRITE, address, size, address);
    if (trapCause != Trap.NONE) {
      return;
    }
    final int rd = Instruction.target(instruction);
    if (wordOp == Op.SC_W) {
      storeConditional(rd, address, physical, size, operand);
      return;
    }
    final long stored = readPhysical(physical, size);
    final long old = isDouble ? stored : (int) stored;
    access.load(address);
    if (isLoad) {
      reservation = physical;
    } else {
      final long value = Arithmetic.atomicResult(wordOp, old, isDouble ? operand : (int) operand);
      access.store(address, size, value);
      writePhysical(physical, size, value);
    }
    registers[rd] = old;
  }

  private void storeConditional(
      final int rd, final long address, final long physical, final int size, final long value) {
    final boolean succeeds = reservation == physical;
    reservation = NO_RESERVATION;
    if (succeeds) {
      access.store(address, size, value);
      writePhysical(physical, size, value);
    }
    registers[rd] = succeeds ? 0 : 1;
  }
}
