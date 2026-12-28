package io.github.ghiloufibg.ymir.tests;

import io.github.ghiloufibg.ymir.cpu.ExecutionListener;
import io.github.ghiloufibg.ymir.cpu.Hart;
import io.github.ghiloufibg.ymir.cpu.Instruction;
import io.github.ghiloufibg.ymir.cpu.MemoryAccess;

/** Reduces a trace too long to keep to one number that depends on every instruction and result. */
final class TraceFingerprint implements ExecutionListener {
  private static final long PRIME = 0x100_0000_01B3L;

  private final Hart hart;
  private long hash = 0xCBF2_9CE4_8422_2325L;
  private long count;

  TraceFingerprint(final Hart hart) {
    this.hart = hart;
  }

  private void mix(final long value) {
    hash = (hash ^ value) * PRIME;
    hash ^= hash >>> 32;
  }

  @Override
  public void retired(
      final int privilege,
      final long pc,
      final int raw,
      final long instruction,
      final MemoryAccess access) {
    count++;
    mix(pc);
    mix(raw);
    mix(hart.register(Instruction.rd(instruction)));
  }

  @Override
  public void trapped(final int cause, final boolean interrupt, final long pc, final long value) {
    mix(cause);
    mix(pc);
  }

  @Override
  public String toString() {
    return "%d instructions, fingerprint %016x".formatted(count, hash);
  }
}
