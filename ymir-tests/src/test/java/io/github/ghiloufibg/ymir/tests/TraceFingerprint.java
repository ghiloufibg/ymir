package io.github.ghiloufibg.ymir.tests;

import io.github.ghiloufibg.ymir.cpu.ExecutionListener;
import io.github.ghiloufibg.ymir.cpu.Hart;
import io.github.ghiloufibg.ymir.cpu.Instruction;
import io.github.ghiloufibg.ymir.cpu.MemoryAccess;
import io.github.ghiloufibg.ymir.machine.Machine;

/** Reduces a trace too long to keep to one number that depends on every instruction and result. */
final class TraceFingerprint implements ExecutionListener {
  private static final long PRIME = 0x100_0000_01B3L;

  private final Machine machine;
  private long hash = 0xCBF2_9CE4_8422_2325L;
  private long count;

  private TraceFingerprint(final Machine machine) {
    this.machine = machine;
  }

  /** Of all harts together, including the order in which they run. */
  static TraceFingerprint of(final Machine machine) {
    final TraceFingerprint fingerprint = new TraceFingerprint(machine);
    machine.harts().forEach(hart -> hart.setListener(fingerprint));
    return fingerprint;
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
    final Hart hart = machine.hart();
    mix(hart.id());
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
