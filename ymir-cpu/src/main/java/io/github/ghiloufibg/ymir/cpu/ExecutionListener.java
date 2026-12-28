package io.github.ghiloufibg.ymir.cpu;

/** Observes the hart, for traces. Only called in the reference interpreter. */
public interface ExecutionListener {
  /**
   * After an instruction retired. The registers hold its results.
   *
   * @param privilege the level it executed at
   * @param raw its bits, only the low half being meaningful for a compressed instruction
   */
  void retired(int privilege, long pc, int raw, long instruction, MemoryAccess access);

  /** After a trap was taken. */
  default void trapped(final int cause, final boolean interrupt, final long pc, final long value) {}
}
