package io.github.ghiloufibg.ymir.tests;

import io.github.ghiloufibg.ymir.machine.Machine;
import java.util.Random;

/**
 * A page of random user-level instructions. Register s0 points to data, and s1 into the code, so
 * that some stores change the program itself. Faults lead back to the start.
 */
final class RandomProgram {
  private static final long CODE = 0x8000_0000L;
  private static final long DATA = CODE + 0x4000;
  private static final int LENGTH = 1024;
  private static final int MTVEC = 0x305;

  private static final int[] BRANCHES = {0, 1, 4, 5, 6, 7};
  private static final int[] WORD_OPERATIONS = {0, 1, 5};
  private static final int[] WORD_DIVISIONS = {0, 4, 5, 6, 7};

  private RandomProgram() {}

  static void load(final Machine machine, final long seed) {
    final Random random = new Random(seed);
    for (int i = 0; i < LENGTH; i++) {
      machine.ram().write(CODE + 4L * i, 4, instruction(random));
    }
    for (int i = 0; i < 512; i++) {
      machine.ram().write(DATA + 8L * i, 8, random.nextLong());
    }
    for (int i = 1; i < 32; i++) {
      final long[] choices = {random.nextLong(), random.nextInt(), random.nextInt(4), -1, 1L << 63};
      machine.hart().setRegister(i, choices[random.nextInt(choices.length)]);
    }
    machine.hart().setRegister(8, DATA + 2048);
    machine.hart().setRegister(9, CODE + 2048);
    machine.hart().control().write(MTVEC, CODE);
    machine.hart().setPc(CODE);
  }

  private static int instruction(final Random random) {
    // Never s0 or s1.
    final int rd = (random.nextInt(4) == 0 ? 0 : 10 + random.nextInt(8)) << 7;
    final int rs1 = random.nextInt(18) << 15;
    final int rs2 = random.nextInt(18) << 20;
    final int function = random.nextInt(8);
    final int function3 = function << 12;
    final int immediate = random.nextInt(4096) << 20;
    final int alternative = random.nextBoolean() ? 1 << 30 : 0;
    return switch (random.nextInt(16)) {
      case 0 -> random.nextInt() & 0xFFFFF000 | rd | 0x37; // lui
      case 1 -> random.nextInt() & 0xFFFFF000 | rd | 0x17; // auipc
      case 2, 3 -> immediateOperation(random, function, rs1) | rd | 0x13;
      case 4, 5 ->
          (function == 0 || function == 5 ? alternative : 0) | rs2 | rs1 | function3 | rd | 0x33;
      case 6 -> 1 << 25 | rs2 | rs1 | function3 | rd | 0x33; // M
      case 7 -> immediate | rs1 | rd | 0x1B; // addiw
      case 8 -> {
        final int operation = WORD_OPERATIONS[random.nextInt(3)];
        yield (operation == 1 ? 0 : alternative) | rs2 | rs1 | operation << 12 | rd | 0x3B;
      }
      case 9 -> 1 << 25 | rs2 | rs1 | WORD_DIVISIONS[random.nextInt(5)] << 12 | rd | 0x3B;
      case 10, 11 -> immediate | 8 << 15 | random.nextInt(7) << 12 | rd | 0x03; // loads
      case 12 -> store(random, random.nextInt(8) == 0 ? 9 : 8, rs2);
      case 13, 14 -> branch(random, rs1, rs2);
      default -> jump(random, rd);
    };
  }

  private static int immediateOperation(final Random random, final int function, final int rs1) {
    final int shift = random.nextInt(64) << 20;
    final int immediate =
        switch (function) {
          case 1 -> shift;
          case 5 -> shift | (random.nextBoolean() ? 1 << 30 : 0);
          default -> random.nextInt(4096) << 20;
        };
    return immediate | rs1 | function << 12;
  }

  private static int store(final Random random, final int base, final int rs2) {
    final int offset = random.nextInt(4096);
    return offset >> 5 << 25
        | rs2
        | base << 15
        | random.nextInt(4) << 12
        | (offset & 31) << 7
        | 0x23;
  }

  /** Up to 60 bytes away, in either direction. */
  private static int branch(final Random random, final int rs1, final int rs2) {
    final int offset = (random.nextInt(31) - 15) * 4;
    return (offset >> 12 & 1) << 31
        | (offset >> 5 & 0x3F) << 25
        | rs2
        | rs1
        | BRANCHES[random.nextInt(BRANCHES.length)] << 12
        | (offset >> 1 & 0xF) << 8
        | (offset >> 11 & 1) << 7
        | 0x63;
  }

  /** Up to 200 bytes away, in either direction. */
  private static int jump(final Random random, final int rd) {
    final int offset = (random.nextInt(101) - 50) * 4;
    return (offset >> 20 & 1) << 31
        | (offset >> 1 & 0x3FF) << 21
        | (offset >> 11 & 1) << 20
        | (offset >> 12 & 0xFF) << 12
        | rd
        | 0x6F;
  }
}
