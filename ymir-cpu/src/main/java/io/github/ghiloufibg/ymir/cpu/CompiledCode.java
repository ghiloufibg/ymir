package io.github.ghiloufibg.ymir.cpu;

/** Guest code as Java bytecode. It starts at one instruction and never leaves the page. */
interface CompiledCode {
  /**
   * Executes at most this many instructions, and leaves the next program counter in the context.
   *
   * @param page the virtual address of the page, which may differ between calls
   * @return twice the number of instructions executed, plus one if the code ended with a jump. If
   *     it did not, the next instruction is one that compiled code cannot execute now.
   */
  long run(CompiledContext context, long[] registers, long page, long limit, int dataContext);
}
