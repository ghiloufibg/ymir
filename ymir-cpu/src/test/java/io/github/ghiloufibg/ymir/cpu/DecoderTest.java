package io.github.ghiloufibg.ymir.cpu;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class DecoderTest {
  @Test
  void unpacks_every_field() {
    final long sub = Decoder.decode(0x40C5_8533); // sub a0, a1, a2

    assertThat(Instruction.op(sub)).isEqualTo(Op.SUB);
    assertThat(Instruction.rd(sub)).isEqualTo(10);
    assertThat(Instruction.rs1(sub)).isEqualTo(11);
    assertThat(Instruction.rs2(sub)).isEqualTo(12);
    assertThat(Instruction.length(sub)).isEqualTo(4);
  }

  @Test
  void sign_extends_immediates() {
    assertThat(Instruction.immediate(Decoder.decode(0xFFF0_0513))).isEqualTo(-1); // li a0, -1
    assertThat(Instruction.immediate(Decoder.decode(0x8000_0537))).isEqualTo(-0x8000_0000L); // lui
    assertThat(Instruction.immediate(Decoder.decode(0xFE00_0EE3))).isEqualTo(-4); // beq . - 4
    assertThat(Instruction.immediate(Decoder.decode(0xFFDF_F06F))).isEqualTo(-4); // j . - 4
  }

  @Test
  void compressed_instructions_keep_their_length() {
    final long move = Decoder.decode(0x1234_852E); // c.mv a0, a1, with garbage above

    assertThat(Instruction.op(move)).isEqualTo(Op.ADD);
    assertThat(Instruction.rd(move)).isEqualTo(10);
    assertThat(Instruction.rs2(move)).isEqualTo(11);
    assertThat(Instruction.length(move)).isEqualTo(2);
  }

  @Test
  void reserved_encodings_are_illegal() {
    final int[] reserved = {
      0x0000_0000, // All zeros, defined illegal.
      0xFFFF_FFFF, // All ones, defined illegal.
      0x0000_2001, // c.addiw with rd = x0
      0x0000_4002, // c.lwsp with rd = x0
      0x0000_8002, // c.jr with rs1 = x0
      0x0000_6101, // c.addi16sp with a zero immediate
      0x0000_1007, // A floating-point load of no existing width.
      0x04C5_F553, // fadd in half precision
      0x4205_F553 | 2 << 20, // fcvt.d from no existing format
      0x5815_F553, // fsqrt with rs2 != 0
      0x0000_7003, // A load of no existing width.
      0x4000_1013, // slli with a wrong function
      0x1010_202F // lr.w with rs2 != 0
    };
    for (final int raw : reserved) {
      assertThat(Instruction.op(Decoder.decode(raw))).as("%08x", raw).isEqualTo(Op.ILLEGAL);
    }
  }

  @Test
  void every_encoding_decodes_without_failing() {
    for (int half = 0; half < 0x10000; half++) {
      assertThat(Instruction.op(Decoder.decode(half))).isBetween(1, 0xFF);
      assertThat(Instruction.op(Decoder.decode(half * 0x9E37_79B1 | 3))).isBetween(1, 0xFF);
    }
  }
}
