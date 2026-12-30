package io.github.ghiloufibg.ymir.debugger;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class DisassemblerTest {
  private final Disassembler disassembler =
      new Disassembler(new SymbolTable(Map.of("loop", 0x1000L)));

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      textBlock =
          """
          40C58533 | sub        a0, a1, a2
          FFF00513 | addi       a0, zero, -1
          80000537 | lui        a0, 0x80000
          0085B503 | ld         a0, 8(a1)
          FEA5BC23 | sd         a0, -8(a1)
          0000006F | jal        zero, 0x0000000000001000 <loop>
          00B50463 | beq        a0, a1, 0x0000000000001008 <loop+0x8>
          18029073 | csrrw      zero, satp, t0
          10016073 | csrrsi     zero, sstatus, 2
          7C002573 | csrrs      a0, 0x7c0, zero
          00C5B52F | amoadd.d   a0, a2, (a1)
          1005B52F | lr.d       a0, (a1)
          12B50073 | sfence.vma a0, a1
          0100000F | pause
          852E     | add        a0, zero, a1
          10200073 | sret
          2588     | fld        fa0, 8(a1)
          B022     | fsd        fs0, 32(sp)
          FEA5AE27 | fsw        fa0, -4(a1)
          6AC5F543 | fmadd.d    fa0, fa1, fa2, fa3
          68C5954B | fnmsub.s   fa0, fa1, fa2, fa3, rtz
          00C5F553 | fadd.s     fa0, fa1, fa2
          5A0FF053 | fsqrt.d    ft0, ft11
          C2051553 | fcvt.w.d   a0, fa0, rtz
          4015F553 | fcvt.s.d   fa0, fa1
          D235F553 | fcvt.d.lu  fa0, a1
          E0050553 | fmv.x.w    a0, fa0
          A2B52553 | feq.d      a0, fa0, fa1
          E00D9553 | fclass.s   a0, fs11
          00359573 | csrrw      a0, fcsr, a1
          00000000 | illegal
          """)
  void disassemblesInstructions(final String raw, final String expected) {
    assertThat(disassembler.disassemble(Integer.parseUnsignedInt(raw, 16), 0x1000))
        .isEqualTo(expected);
  }
}
