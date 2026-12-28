package io.github.ghiloufibg.ymir.cpu;

import static io.github.ghiloufibg.ymir.cpu.Instruction.immediate;
import static io.github.ghiloufibg.ymir.cpu.Instruction.length;
import static io.github.ghiloufibg.ymir.cpu.Instruction.rd;
import static io.github.ghiloufibg.ymir.cpu.Instruction.rs1;
import static io.github.ghiloufibg.ymir.cpu.Instruction.rs2;
import static io.github.ghiloufibg.ymir.cpu.Instruction.target;

import io.github.ghiloufibg.ymir.memory.DecodedPages;
import io.github.ghiloufibg.ymir.memory.Ram;
import io.github.ghiloufibg.ymir.mmu.Access;
import io.github.ghiloufibg.ymir.mmu.Tlb;
import java.lang.foreign.MemorySegment;

/**
 * Executes the common instructions quickly: from decoded pages, with the program counter and the
 * cycle count in local variables. Whatever is not common (a TLB miss, a device, a trap, a system
 * instruction) is left to the reference interpreter, one step at a time.
 *
 * <p>Only a step of the reference interpreter can change the privilege level, the TLB or a pending
 * interrupt, so between two of them none of these needs checking.
 */
final class FastInterpreter {
  private static final long PAGE = ~0xFFFL;

  private final Hart hart;
  private final ControlRegisters control;
  private final long[] registers;
  private final Tlb tlb;
  private final MemorySegment ram;
  private final DecodedPages decodedPages;
  private final CompiledContext context;

  /** Null if disabled. */
  private final Compiler compiler;

  FastInterpreter(
      final Hart hart,
      final long[] registers,
      final FloatingPointUnit floatingPoint,
      final Ram ram,
      final Compiler compiler) {
    this.hart = hart;
    this.control = hart.control();
    this.registers = registers;
    this.tlb = hart.translator().tlb();
    this.ram = ram.segment();
    this.decodedPages = ram.decodedPages();
    this.context = new CompiledContext(tlb, ram, floatingPoint);
    this.compiler = compiler;
  }

  void run(final long cycleLimit) {
    if (compiler != null) {
      compiler.collect();
    }
    while (!hart.needsAttention() && control.cycles() < cycleLimit) {
      if (control.interruptToTake() == Trap.NONE) {
        final long start = control.cycles();
        final long executed = runCommon(cycleLimit - start);
        control.setCounters(start + executed, control.retired() + executed);
        if (start + executed >= cycleLimit) {
          return;
        }
      }
      hart.step();
    }
  }

  /**
   * Executes up to this many instructions, and stops early at the first uncommon one. Returns how
   * many it executed.
   *
   * <p>HotSpot never compiles a method of more than 8000 bytes of bytecode. This one must stay
   * smaller.
   */
  private long runCommon(final long limit) {
    final long[] x = registers;
    final MemorySegment ram = this.ram;
    final int fetchContext = control.fetchContext();
    final int dataContext = control.dataContext();
    long pc = hart.pc();
    long executed = 0;

    nextPage:
    while (true) {
      final long page = pc & PAGE;
      final long codeOffset = tlb.lookup(Access.EXECUTE, fetchContext, page, 1);
      if (codeOffset == Tlb.MISS) {
        break;
      }
      final long[] code = decodedPages.page(codeOffset);

      if (compiler != null) {
        final CompiledCode compiled =
            compiler.enter(compiler.page(codeOffset, code), codeOffset, pc);
        if (compiled != null) {
          final long result = compiled.run(context, x, page, limit - executed, dataContext);
          executed += result >>> 1;
          pc = context.pc;
          if ((result & 1) != 0) {
            continue;
          }
        }
      }

      while ((pc & PAGE) == page) {
        if (executed == limit) {
          break nextPage;
        }
        long d = code[(int) pc >>> 1 & 2047];
        if (d == 0) {
          d = decode(code, codeOffset, pc);
        }
        switch ((int) d & 0xFF) {
          case Op.LUI -> x[target(d)] = immediate(d);
          case Op.AUIPC -> x[target(d)] = pc + immediate(d);
          case Op.ADDI -> x[target(d)] = x[rs1(d)] + immediate(d);
          case Op.SLTI -> x[target(d)] = x[rs1(d)] < immediate(d) ? 1 : 0;
          case Op.SLTIU -> x[target(d)] = Long.compareUnsigned(x[rs1(d)], immediate(d)) < 0 ? 1 : 0;
          case Op.XORI -> x[target(d)] = x[rs1(d)] ^ immediate(d);
          case Op.ORI -> x[target(d)] = x[rs1(d)] | immediate(d);
          case Op.ANDI -> x[target(d)] = x[rs1(d)] & immediate(d);
          case Op.SLLI -> x[target(d)] = x[rs1(d)] << immediate(d);
          case Op.SRLI -> x[target(d)] = x[rs1(d)] >>> immediate(d);
          case Op.SRAI -> x[target(d)] = x[rs1(d)] >> immediate(d);
          case Op.ADDIW -> x[target(d)] = (int) (x[rs1(d)] + immediate(d));
          case Op.SLLIW -> x[target(d)] = (int) x[rs1(d)] << immediate(d);
          case Op.SRLIW -> x[target(d)] = (int) x[rs1(d)] >>> immediate(d);
          case Op.SRAIW -> x[target(d)] = (int) x[rs1(d)] >> immediate(d);
          case Op.ADD -> x[target(d)] = x[rs1(d)] + x[rs2(d)];
          case Op.SUB -> x[target(d)] = x[rs1(d)] - x[rs2(d)];
          case Op.SLL -> x[target(d)] = x[rs1(d)] << x[rs2(d)];
          case Op.SLT -> x[target(d)] = x[rs1(d)] < x[rs2(d)] ? 1 : 0;
          case Op.SLTU -> x[target(d)] = Long.compareUnsigned(x[rs1(d)], x[rs2(d)]) < 0 ? 1 : 0;
          case Op.XOR -> x[target(d)] = x[rs1(d)] ^ x[rs2(d)];
          case Op.SRL -> x[target(d)] = x[rs1(d)] >>> x[rs2(d)];
          case Op.SRA -> x[target(d)] = x[rs1(d)] >> x[rs2(d)];
          case Op.OR -> x[target(d)] = x[rs1(d)] | x[rs2(d)];
          case Op.AND -> x[target(d)] = x[rs1(d)] & x[rs2(d)];
          case Op.ADDW -> x[target(d)] = (int) (x[rs1(d)] + x[rs2(d)]);
          case Op.SUBW -> x[target(d)] = (int) (x[rs1(d)] - x[rs2(d)]);
          case Op.SLLW -> x[target(d)] = (int) x[rs1(d)] << (int) x[rs2(d)];
          case Op.SRLW -> x[target(d)] = (int) x[rs1(d)] >>> (int) x[rs2(d)];
          case Op.SRAW -> x[target(d)] = (int) x[rs1(d)] >> (int) x[rs2(d)];
          case Op.MUL -> x[target(d)] = x[rs1(d)] * x[rs2(d)];
          case Op.MULHU -> x[target(d)] = Math.unsignedMultiplyHigh(x[rs1(d)], x[rs2(d)]);
          case Op.MULW -> x[target(d)] = (int) (x[rs1(d)] * x[rs2(d)]);
          case Op.DIVU -> x[target(d)] = Arithmetic.divideUnsigned(x[rs1(d)], x[rs2(d)]);
          case Op.REMU -> x[target(d)] = Arithmetic.remainderUnsigned(x[rs1(d)], x[rs2(d)]);
          case Op.DIVW -> x[target(d)] = Arithmetic.divide((int) x[rs1(d)], (int) x[rs2(d)]);
          case Op.REMW -> x[target(d)] = Arithmetic.remainder((int) x[rs1(d)], (int) x[rs2(d)]);
          case Op.DIVUW ->
              x[target(d)] = Arithmetic.divideUnsigned((int) x[rs1(d)], (int) x[rs2(d)]);
          case Op.REMUW ->
              x[target(d)] = Arithmetic.remainderUnsigned((int) x[rs1(d)], (int) x[rs2(d)]);
          case Op.BEQ -> {
            if (x[rs1(d)] == x[rs2(d)]) {
              pc += immediate(d);
              executed++;
              if (compiler != null && immediate(d) < 0) {
                continue nextPage;
              }
              continue;
            }
          }
          case Op.BNE -> {
            if (x[rs1(d)] != x[rs2(d)]) {
              pc += immediate(d);
              executed++;
              if (compiler != null && immediate(d) < 0) {
                continue nextPage;
              }
              continue;
            }
          }
          case Op.BLT -> {
            if (x[rs1(d)] < x[rs2(d)]) {
              pc += immediate(d);
              executed++;
              if (compiler != null && immediate(d) < 0) {
                continue nextPage;
              }
              continue;
            }
          }
          case Op.BGE -> {
            if (x[rs1(d)] >= x[rs2(d)]) {
              pc += immediate(d);
              executed++;
              if (compiler != null && immediate(d) < 0) {
                continue nextPage;
              }
              continue;
            }
          }
          case Op.BLTU -> {
            if (Long.compareUnsigned(x[rs1(d)], x[rs2(d)]) < 0) {
              pc += immediate(d);
              executed++;
              if (compiler != null && immediate(d) < 0) {
                continue nextPage;
              }
              continue;
            }
          }
          case Op.BGEU -> {
            if (Long.compareUnsigned(x[rs1(d)], x[rs2(d)]) >= 0) {
              pc += immediate(d);
              executed++;
              if (compiler != null && immediate(d) < 0) {
                continue nextPage;
              }
              continue;
            }
          }
          case Op.JAL -> {
            x[target(d)] = pc + length(d);
            pc += immediate(d);
            executed++;
            if (compiler != null) {
              continue nextPage;
            }
            continue;
          }
          case Op.JALR -> {
            final long destination = x[rs1(d)] + immediate(d) & ~1L;
            x[target(d)] = pc + length(d);
            pc = destination;
            executed++;
            if (compiler != null) {
              continue nextPage;
            }
            continue;
          }
          case Op.FENCE, Op.FENCE_I -> {
            // Writes drop decoded instructions at once, so there is nothing to wait for.
          }
          case Op.LB -> {
            final long offset = tlb.lookup(Access.READ, dataContext, x[rs1(d)] + immediate(d), 1);
            if (offset == Tlb.MISS) {
              break nextPage;
            }
            x[target(d)] = ram.get(Ram.BYTE, offset);
          }
          case Op.LH -> {
            final long offset = tlb.lookup(Access.READ, dataContext, x[rs1(d)] + immediate(d), 2);
            if (offset == Tlb.MISS) {
              break nextPage;
            }
            x[target(d)] = ram.get(Ram.SHORT, offset);
          }
          case Op.LW -> {
            final long offset = tlb.lookup(Access.READ, dataContext, x[rs1(d)] + immediate(d), 4);
            if (offset == Tlb.MISS) {
              break nextPage;
            }
            x[target(d)] = ram.get(Ram.INT, offset);
          }
          case Op.LD -> {
            final long offset = tlb.lookup(Access.READ, dataContext, x[rs1(d)] + immediate(d), 8);
            if (offset == Tlb.MISS) {
              break nextPage;
            }
            x[target(d)] = ram.get(Ram.LONG, offset);
          }
          case Op.LBU -> {
            final long offset = tlb.lookup(Access.READ, dataContext, x[rs1(d)] + immediate(d), 1);
            if (offset == Tlb.MISS) {
              break nextPage;
            }
            x[target(d)] = ram.get(Ram.BYTE, offset) & 0xFF;
          }
          case Op.LHU -> {
            final long offset = tlb.lookup(Access.READ, dataContext, x[rs1(d)] + immediate(d), 2);
            if (offset == Tlb.MISS) {
              break nextPage;
            }
            x[target(d)] = ram.get(Ram.SHORT, offset) & 0xFFFF;
          }
          case Op.LWU -> {
            final long offset = tlb.lookup(Access.READ, dataContext, x[rs1(d)] + immediate(d), 4);
            if (offset == Tlb.MISS) {
              break nextPage;
            }
            x[target(d)] = ram.get(Ram.INT, offset) & 0xFFFF_FFFFL;
          }
          case Op.SB -> {
            final long offset = tlb.lookup(Access.WRITE, dataContext, x[rs1(d)] + immediate(d), 1);
            if (offset == Tlb.MISS || decodedPages.isDecoded(offset)) {
              break nextPage;
            }
            ram.set(Ram.BYTE, offset, (byte) x[rs2(d)]);
          }
          case Op.SH -> {
            final long offset = tlb.lookup(Access.WRITE, dataContext, x[rs1(d)] + immediate(d), 2);
            if (offset == Tlb.MISS || decodedPages.isDecoded(offset)) {
              break nextPage;
            }
            ram.set(Ram.SHORT, offset, (short) x[rs2(d)]);
          }
          case Op.SW -> {
            final long offset = tlb.lookup(Access.WRITE, dataContext, x[rs1(d)] + immediate(d), 4);
            if (offset == Tlb.MISS || decodedPages.isDecoded(offset)) {
              break nextPage;
            }
            ram.set(Ram.INT, offset, (int) x[rs2(d)]);
          }
          case Op.SD -> {
            final long offset = tlb.lookup(Access.WRITE, dataContext, x[rs1(d)] + immediate(d), 8);
            if (offset == Tlb.MISS || decodedPages.isDecoded(offset)) {
              break nextPage;
            }
            ram.set(Ram.LONG, offset, x[rs2(d)]);
          }
          default -> {
            if (!executeFloatingPoint(d, dataContext)) {
              break nextPage;
            }
          }
        }
        pc += length(d);
        executed++;
      }
    }
    hart.setPc(pc);
    return executed;
  }

  /** Returns false if the instruction is another one, or needs the reference interpreter. */
  private boolean executeFloatingPoint(final long instruction, final int dataContext) {
    final int op = Instruction.op(instruction);
    if (!Op.isFloatingPoint(op)) {
      return false;
    }
    final long integer = registers[rs1(instruction)];
    if (op <= Op.FSD) {
      context.accessFloatingPoint(
          op, dataContext, integer + immediate(instruction), rd(instruction), rs2(instruction));
      return !context.missed;
    }
    final long result = CompiledContext.compute(context, instruction, integer);
    if (!context.missed && Op.writesInteger(op)) {
      registers[target(instruction)] = result;
    }
    return !context.missed;
  }

  /** Returns 0, which no case handles, for an instruction that continues on the next page. */
  private long decode(final long[] code, final long codeOffset, final long pc) {
    final long offset = codeOffset + (pc & 0xFFF);
    final int low = ram.get(Ram.SHORT, offset) & 0xFFFF;
    if (!Decoder.isCompressed(low) && (pc & 0xFFF) == 0xFFE) {
      return 0;
    }
    final int raw = Decoder.isCompressed(low) ? low : ram.get(Ram.INT, offset);
    final long decoded = Decoder.decode(raw);
    code[(int) pc >>> 1 & 2047] = decoded;
    return decoded;
  }
}
