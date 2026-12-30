package io.github.ghiloufibg.ymir.tests;

import io.github.ghiloufibg.ymir.core.MemoryMap;
import io.github.ghiloufibg.ymir.cpu.Hart;
import io.github.ghiloufibg.ymir.machine.Machine;
import java.util.Random;

/**
 * A page of random user-level instructions, with floating point in most programs. Register s0
 * points to data, and s1 into the code, so that some stores change the program itself. Faults lead
 * back to the start.
 */
final class RandomProgram {
  private static final long CODE = 0x8000_0000L;
  private static final long DATA = CODE + 0x4000;
  private static final int LENGTH = 1024;
  private static final int MSTATUS = 0x300;
  private static final int MIE = 0x304;
  private static final int MTVEC = 0x305;
  private static final long FLOATING_POINT_ON = 1L << 13;

  /** The upper 7 bits of single precision instructions, without the fused ones. */
  private static final int[] FLOATING_POINT = {
    0x00, 0x04, 0x08, 0x0C, 0x2C, 0x10, 0x14, 0x20, 0x50, 0x60, 0x68, 0x70, 0x78
  };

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
    for (final Hart hart : machine.harts()) {
      setRegisters(hart, random, seed % 8 != 0);
    }
  }

  /** Lets the harts of the machine disturb each other as much as possible. */
  static void loadForManyHarts(final Machine machine, final long seed) {
    load(machine, seed);
    final Random random = new Random(seed);
    for (int i = 0; i < LENGTH; i++) {
      if (random.nextInt(6) == 0) {
        machine.ram().write(CODE + 4L * i, 4, communication(random));
      }
    }
    for (final Hart hart : machine.harts()) {
      hart.setRegister(18, MemoryMap.CLINT_BASE);
      hart.control().write(MIE, 1 << 3);
      hart.control().write(MSTATUS, FLOATING_POINT_ON | random.nextInt(2) << 3);
      hart.setPc(CODE + 4L * random.nextInt(LENGTH));
    }
  }

  private static int communication(final Random random) {
    final int rd = 10 + random.nextInt(8) << 7;
    final int rs2 = random.nextInt(18) << 20;
    return switch (random.nextInt(9)) {
      case 0, 1 -> 0x1004_302F | rd; // lr.d rd, (s0)
      case 2, 3 -> 0x1804_302F | rs2 | rd; // sc.d rd, rs2, (s0)
      case 4 -> 0x0004_302F | rs2 | rd; // amoadd.d rd, rs2, (s0)
      case 5, 6 -> 0x0009_2023 | rs2 | random.nextInt(4) << 9; // sw rs2, 0-12(s2): interrupts
      case 7 -> 0x1050_0073; // wfi
      default -> 0x0100_000F; // pause
    };
  }

  private static void setRegisters(
      final Hart hart, final Random random, final boolean floatingPoint) {
    for (int i = 1; i < 32; i++) {
      final long[] choices = {random.nextLong(), random.nextInt(), random.nextInt(4), -1, 1L << 63};
      hart.setRegister(i, choices[random.nextInt(choices.length)]);
    }
    for (int i = 0; i < 32; i++) {
      hart.setFloatingPointRegister(i, floatingPointValue(random));
    }
    hart.control().write(MSTATUS, floatingPoint ? FLOATING_POINT_ON : 0);
    hart.setRegister(8, DATA + 2048);
    hart.setRegister(9, CODE + 2048);
    hart.control().write(MTVEC, CODE);
    hart.setPc(CODE);
  }

  private static long floatingPointValue(final Random random) {
    final float single = (random.nextInt(2001) - 1000) / 8f;
    return switch (random.nextInt(5)) {
      case 0 -> random.nextLong();
      case 1 -> Double.doubleToRawLongBits(random.nextGaussian());
      case 2 -> Double.doubleToRawLongBits(random.nextInt(100));
      case 3 -> 0xFFFF_FFFFL << 32 | random.nextInt();
      default -> 0xFFFF_FFFFL << 32 | Integer.toUnsignedLong(Float.floatToRawIntBits(single));
    };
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
    return switch (random.nextInt(21)) {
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
      case 12 -> store(random, random.nextInt(4), random.nextInt(8) == 0 ? 9 : 8, rs2);
      case 13, 14 -> branch(random, rs1, rs2);
      case 15 -> jump(random, rd);
      case 16 -> immediate | 8 << 15 | (2 + random.nextInt(2)) << 12 | rd | 0x07; // flw, fld
      case 17 -> store(random, 2 + random.nextInt(2), 8, rs2) | 4; // fsw, fsd
      case 18 -> fused(random, rs1, rs2) | rd;
      default -> floatingPoint(random, rs1, rs2) | rd;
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

  /** Mostly valid rounding modes: a trap would restart the program. */
  private static int roundingMode(final Random random) {
    final int mode = random.nextInt(40);
    return mode < 8 ? mode : mode < 24 ? 7 : mode % 5;
  }

  private static int fused(final Random random, final int rs1, final int rs2) {
    final int format = random.nextInt(2) << 25;
    final int code = 0x43 | random.nextInt(4) << 2;
    return random.nextInt(18) << 27 | format | rs2 | rs1 | roundingMode(random) << 12 | code;
  }

  private static int floatingPoint(final Random random, final int rs1, final int rs2) {
    final int kind = FLOATING_POINT[random.nextInt(FLOATING_POINT.length)];
    final int format = random.nextInt(2);
    final int secondField =
        switch (kind) {
          case 0x20 -> 1 - format;
          case 0x60, 0x68 -> random.nextInt(4);
          case 0x2C, 0x70, 0x78 -> 0;
          default -> rs2 >>> 20;
        };
    final int function =
        switch (kind) {
          case 0x10, 0x50 -> random.nextInt(3);
          case 0x14, 0x70 -> random.nextInt(2);
          case 0x78 -> 0;
          default -> roundingMode(random);
        };
    return (kind | format) << 25 | secondField << 20 | rs1 | function << 12 | 0x53;
  }

  private static int store(final Random random, final int width, final int base, final int rs2) {
    final int offset = random.nextInt(4096);
    return offset >> 5 << 25 | rs2 | base << 15 | width << 12 | (offset & 31) << 7 | 0x23;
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
