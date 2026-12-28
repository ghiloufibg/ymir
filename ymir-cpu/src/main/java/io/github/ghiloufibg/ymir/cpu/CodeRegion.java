package io.github.ghiloufibg.ymir.cpu;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * The instructions to compile together: those reachable from an entry point without leaving the
 * page, up to a limit. All positions are byte offsets in the page.
 *
 * @param blocks the straight pieces of the region, by the offset of their first instruction
 */
record CodeRegion(int entry, SortedMap<Integer, Block> blocks) {
  private static final int PAGE_SIZE = 4096;

  /**
   * Instructions that always execute together.
   *
   * @param end the offset after the last instruction
   * @param complete whether execution continues at the end, instead of stopping there because
   *     compiled code cannot execute the next instruction
   */
  record Block(List<Long> instructions, int end, boolean complete) {}

  /** Finds the code in a page. */
  static CodeRegion discover(final byte[] page, final int entry, final int maxInstructions) {
    final long[] found = new long[PAGE_SIZE];
    final TreeSet<Integer> starts = new TreeSet<>();
    final Deque<Integer> pending = new ArrayDeque<>(List.of(entry));
    int remaining = maxInstructions;
    while (!pending.isEmpty() && remaining > 0) {
      int offset = pending.remove();
      starts.add(offset);
      while (offset < PAGE_SIZE && found[offset] == 0 && remaining > 0) {
        final long instruction = decode(page, offset);
        final int op = Instruction.op(instruction);
        if (!isCompilable(op)) {
          break;
        }
        found[offset] = instruction;
        remaining--;
        if (isBranch(op) || op == Op.JAL) {
          final long target = offset + Instruction.immediate(instruction);
          if (target >= 0 && target < PAGE_SIZE) {
            pending.add((int) target);
          }
        }
        offset += Instruction.length(instruction);
        if (isBranch(op)) {
          starts.add(offset);
        } else if (op == Op.JAL || op == Op.JALR) {
          break;
        }
      }
    }
    return new CodeRegion(entry, blocks(page, found, starts));
  }

  private static SortedMap<Integer, Block> blocks(
      final byte[] page, final long[] found, final TreeSet<Integer> starts) {
    final SortedMap<Integer, Block> blocks = new TreeMap<>();
    for (final int start : starts) {
      if (start < PAGE_SIZE && found[start] != 0) {
        final List<Long> instructions = new ArrayList<>();
        int offset = start;
        boolean ended = false;
        while (!ended && offset < PAGE_SIZE && found[offset] != 0) {
          instructions.add(found[offset]);
          final int op = Instruction.op(found[offset]);
          offset += Instruction.length(found[offset]);
          ended = op == Op.JAL || op == Op.JALR || isBranch(op) || starts.contains(offset);
        }
        final boolean complete =
            ended || offset >= PAGE_SIZE || isCompilable(Instruction.op(decode(page, offset)));
        blocks.put(start, new Block(List.copyOf(instructions), offset, complete));
      }
    }
    return blocks;
  }

  static boolean isBranch(final int op) {
    return op >= Op.BEQ && op <= Op.BGEU;
  }

  /** The user-level instructions, except atomic ones and environment calls. */
  private static boolean isCompilable(final int op) {
    return op >= Op.LUI && op <= Op.FENCE_I || Op.isFloatingPoint(op);
  }

  /** Returns 0 for an instruction that continues on the next page. */
  private static long decode(final byte[] page, final int offset) {
    final int low = half(page, offset);
    if (Decoder.isCompressed(low)) {
      return Decoder.decode(low);
    }
    return offset == PAGE_SIZE - 2 ? 0 : Decoder.decode(low | half(page, offset + 2) << 16);
  }

  private static int half(final byte[] page, final int offset) {
    return page[offset] & 0xFF | (page[offset + 1] & 0xFF) << 8;
  }
}
