package io.github.ghiloufibg.ymir.debugger;

import io.github.ghiloufibg.ymir.cpu.Decoder;
import io.github.ghiloufibg.ymir.cpu.ExecutionListener;
import io.github.ghiloufibg.ymir.cpu.Hart;
import io.github.ghiloufibg.ymir.cpu.Instruction;
import io.github.ghiloufibg.ymir.cpu.MemoryAccess;
import io.github.ghiloufibg.ymir.cpu.Op;
import java.util.function.Consumer;

/**
 * Formats executed instructions as Spike's {@code --log-commits} does, except that writes to
 * control registers are left out.
 */
public final class SpikeTrace implements ExecutionListener {
  private final Hart hart;
  private final Consumer<String> lines;
  private final StringBuilder line = new StringBuilder(128);

  public SpikeTrace(final Hart hart, final Consumer<String> lines) {
    this.hart = hart;
    this.lines = lines;
  }

  @Override
  public void retired(
      final int privilege,
      final long pc,
      final int raw,
      final long instruction,
      final MemoryAccess access) {
    line.setLength(0);
    line.append("core   ").append(hart.id()).append(": ").append(privilege).append(' ');
    appendHex(pc, 8);
    line.append(" (");
    appendHex(raw, Decoder.isCompressed(raw) ? 2 : 4);
    line.append(')');
    final int rd = Instruction.rd(instruction);
    final int op = Instruction.op(instruction);
    if (Op.isFloatingPoint(op) && !Op.writesInteger(op)) {
      if (op != Op.FSW && op != Op.FSD) {
        line.append(" f").append(rd).append(rd < 10 ? "  " : " ");
        appendHex(hart.floatingPointRegister(rd), 8);
      }
    } else if (rd != 0 && writesRegister(op)) {
      line.append(" x").append(rd).append(rd < 10 ? "  " : " ");
      appendHex(hart.register(rd), 8);
    }
    if (access.loaded()) {
      line.append(" mem ");
      appendHex(access.address(), 8);
    }
    if (access.stored()) {
      line.append(" mem ");
      appendHex(access.address(), 8);
      line.append(' ');
      appendHex(access.storedValue(), access.size());
    }
    lines.accept(line.toString());
  }

  /** In branches and stores, the rd field holds a part of the immediate. */
  private static boolean writesRegister(final int op) {
    final boolean branch = op >= Op.BEQ && op <= Op.BGEU;
    final boolean store = op >= Op.SB && op <= Op.SD;
    final boolean fence = op >= Op.FENCE && op <= Op.PAUSE;
    return !branch && !store && !fence;
  }

  private void appendHex(final long value, final int bytes) {
    line.append("0x");
    for (int shift = 8 * bytes - 4; shift >= 0; shift -= 4) {
      line.append(Character.forDigit((int) (value >>> shift) & 0xF, 16));
    }
  }
}
