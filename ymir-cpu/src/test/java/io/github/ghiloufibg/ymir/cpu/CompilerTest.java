package io.github.ghiloufibg.ymir.cpu;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.ghiloufibg.ymir.memory.Ram;
import io.github.ghiloufibg.ymir.mmu.Tlb;
import java.lang.constant.ClassDesc;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class CompilerTest {
  private static final int ADDI_A0_1 = 0x0015_0513;
  private static final int AUIPC_A1_0 = 0x0000_0597;
  private static final int LD_A2_A0 = 0x0005_3603;
  private static final int JUMP_TO_ITSELF = 0x0000_006F;
  private static final int BACK_4 = 0xFFDF_F06F;
  private static final int ECALL = 0x0000_0073;

  private static final long PAGE = 0x4000_0000L;
  private static final int A0 = 10;

  private final Ram ram = new Ram(0x8000_0000L, 1 << 20);
  private final CompiledContext context = new CompiledContext(new Tlb(), ram, null);
  private final long[] registers = new long[Instruction.DISCARD + 1];

  @AfterEach
  void closeRam() {
    ram.close();
  }

  private static byte[] page(final int offset, final int... instructions) {
    final ByteBuffer page = ByteBuffer.allocate(4096).order(ByteOrder.LITTLE_ENDIAN);
    page.position(offset);
    for (final int instruction : instructions) {
      page.putInt(instruction);
    }
    return page.array();
  }

  /** Checks the number of instructions, the way out and the next program counter. */
  private void assertRun(
      final byte[] page,
      final int entry,
      final long limit,
      final long executed,
      final boolean jumped,
      final long nextOffset) {
    final long result =
        Compiler.compile(page, entry).orElseThrow().run(context, registers, PAGE, limit, 0);
    assertThat(result >>> 1).isEqualTo(executed);
    assertThat((result & 1) != 0).isEqualTo(jumped);
    assertThat(context.pc).isEqualTo(PAGE + nextOffset);
  }

  @Test
  void stops_before_an_instruction_it_cannot_execute() {
    assertRun(page(0, ADDI_A0_1, ADDI_A0_1, ECALL), 0, 100, 2, false, 8);
    assertThat(registers[A0]).isEqualTo(2);
  }

  @Test
  void never_exceeds_the_limit() {
    assertRun(page(0, ADDI_A0_1, BACK_4), 0, 101, 100, false, 0);
    assertThat(registers[A0]).isEqualTo(50);
    assertRun(page(0, ADDI_A0_1, ADDI_A0_1, ECALL), 0, 1, 0, false, 0);
  }

  @Test
  void leaves_with_a_jump_at_the_end_of_the_page() {
    assertRun(page(4092, ADDI_A0_1), 4092, 100, 1, true, 4096);
    assertRun(page(0, BACK_4), 0, 100, 1, true, -4);
  }

  @Test
  void a_missed_access_stops_before_the_load() {
    assertRun(page(0, ADDI_A0_1, LD_A2_A0, ADDI_A0_1, ECALL), 0, 100, 1, false, 4);
    assertThat(context.missed).isTrue();
    assertThat(registers[A0]).isEqualTo(1);
  }

  @Test
  void the_same_code_works_at_any_address() {
    final CompiledCode code = Compiler.compile(page(0, AUIPC_A1_0, ECALL), 0).orElseThrow();

    code.run(context, registers, 0x1000, 100, 0);
    assertThat(registers[11]).isEqualTo(0x1000);
    code.run(context, registers, 0x7000, 100, 0);
    assertThat(registers[11]).isEqualTo(0x7000);
  }

  @Test
  void code_that_starts_with_an_uncommon_instruction_is_not_compiled() {
    assertThat(Compiler.compile(page(0, ECALL), 0)).isEmpty();
    assertThat(Compiler.compile(page(0), 0)).isEmpty();
  }

  @Test
  void an_instruction_across_two_pages_is_not_compiled() {
    final byte[] page = page(0);
    page[4094] = (byte) ADDI_A0_1;

    assertThat(Compiler.compile(page, 4094)).isEmpty();
  }

  @Test
  void long_code_is_compiled_in_part() {
    final int[] instructions = new int[1000];
    Arrays.fill(instructions, ADDI_A0_1);
    final byte[] page = page(0, instructions);

    final CodeRegion region = CodeRegion.discover(page, 0, 60);

    assertThat(region.blocks().get(0).instructions()).hasSize(60);
    assertRun(page, 0, 1000, 60, true, 240);
  }

  @Test
  void the_largest_region_fits_in_what_hotspot_compiles() {
    final int[] branches = new int[1000];
    Arrays.fill(branches, 0x00B5_1463); // bne a0, a1, . + 8
    final CodeRegion region = CodeRegion.discover(page(0, branches), 0, 60);

    final byte[] classFile =
        CodeGenerator.generate(region, ClassDesc.of(CompilerTest.class.getPackageName(), "Test"));

    assertThat(CodeGenerator.methodLength(classFile)).isBetween(1000, 8000);
  }

  @Test
  void compiled_code_is_dropped_when_its_page_is_written() {
    final Compiler compiler = Compiler.eager(ram);
    ram.write(0x8000_0000L, 4, JUMP_TO_ITSELF);
    final Compiler.Page before = compiler.page(0, ram.decodedPages().page(0));
    assertThat(compiler.enter(before, 0, 0x8000_0000L)).isNotNull();

    ram.write(0x8000_0000L, 4, ECALL);
    final Compiler.Page after = compiler.page(0, ram.decodedPages().page(0));

    assertThat(after).isNotSameAs(before);
    assertThat(compiler.enter(after, 0, 0x8000_0000L)).isNull();
  }
}
