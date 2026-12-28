package io.github.ghiloufibg.ymir.cpu;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.ghiloufibg.ymir.memory.Ram;
import io.github.ghiloufibg.ymir.memory.SystemBus;
import io.github.ghiloufibg.ymir.mmu.AddressTranslator;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The state around the arithmetic: registers, control registers and traps. */
class FloatingPointTest {
  private static final long BASE = 0x8000_0000L;
  private static final long DATA = BASE + 0x800;
  private static final long HANDLER = BASE + 0x400;
  private static final long OFF = 0;
  private static final long CLEAN = 2L << 13;
  private static final long STATE = 3L << 13;
  private static final long STATE_DIRTY = 1L << 63;

  private static final int FADD_S = 0x00C5_F553; // fadd.s fa0, fa1, fa2
  private static final int FADD_S_RESERVED = 0x00C5_D553; // with rounding mode 5
  private static final int FEQ_S = 0xA0C5_A553; // feq.s a0, fa1, fa2
  private static final int FLD = 0x0005_3507; // fld fa0, 0(a0)
  private static final int FSD = 0x00A5_3027; // fsd fa0, 0(a0)
  private static final int CSRR_FCSR = 0x0030_2573; // csrrs a0, fcsr, zero
  private static final int CSRW_FRM = 0x0025_9073; // csrrw zero, frm, a1
  private static final int FA0 = 10;
  private static final int FA1 = 11;
  private static final int FA2 = 12;

  private final Ram ram = new Ram(BASE, 4096);
  private final Hart hart =
      new Hart(
          new SystemBus(ram, List.of()),
          ram,
          new AddressTranslator(ram, true),
          () -> 0,
          BASE,
          Engine.REFERENCE);
  private final ControlRegisters control = hart.control();

  @BeforeEach
  void prepareRegisters() {
    control.write(Csr.MTVEC, HANDLER);
    setSingle(FA1, 1.5f);
    setSingle(FA2, 2.25f);
    hart.setRegister(10, DATA);
    control.write(Csr.MSTATUS, CLEAN);
  }

  @AfterEach
  void closeRam() {
    ram.close();
  }

  private void setSingle(final int register, final float value) {
    hart.setFloatingPointRegister(
        register, 0xFFFF_FFFFL << 32 | Integer.toUnsignedLong(Float.floatToRawIntBits(value)));
  }

  private void execute(final int instruction) {
    ram.write(BASE, 4, instruction);
    hart.setPc(BASE);
    hart.step();
  }

  private void assertIllegal(final int instruction) {
    execute(instruction);
    assertThat(hart.pc()).as("%08x", instruction).isEqualTo(HANDLER);
    assertThat(control.read(Csr.MCAUSE)).isEqualTo(Trap.ILLEGAL_INSTRUCTION);
    assertThat(control.read(Csr.MTVAL)).isEqualTo(Integer.toUnsignedLong(instruction));
  }

  private boolean isDirty() {
    final long status = control.read(Csr.MSTATUS);
    return (status & STATE) == STATE && status < 0;
  }

  @Test
  void a_single_result_is_boxed_and_makes_the_state_dirty() {
    execute(FADD_S);

    assertThat(hart.floatingPointRegister(FA0)).isEqualTo(0xFFFF_FFFF_4070_0000L); // 3.75
    assertThat(isDirty()).isTrue();
    assertThat(control.read(Csr.SSTATUS) & STATE_DIRTY).isNotZero();
  }

  @Test
  void a_single_without_its_box_is_not_a_number() {
    hart.setFloatingPointRegister(FA1, 0x3FC0_0000L);

    execute(FADD_S);

    assertThat(hart.floatingPointRegister(FA0)).isEqualTo(0xFFFF_FFFF_7FC0_0000L);
  }

  @Test
  void everything_is_illegal_while_floating_point_is_off() {
    control.write(Csr.MSTATUS, OFF);
    final long before = hart.floatingPointRegister(FA0);
    ram.write(DATA, 8, 42);

    for (final int instruction : new int[] {FADD_S, FEQ_S, FLD, FSD, CSRR_FCSR, CSRW_FRM}) {
      assertIllegal(instruction);
    }
    assertThat(hart.floatingPointRegister(FA0)).isEqualTo(before);
    assertThat(ram.read(DATA, 8)).isEqualTo(42);
    assertThat(control.read(Csr.MSTATUS) & STATE).isZero();
  }

  @Test
  void a_reserved_rounding_mode_is_illegal() {
    assertIllegal(FADD_S_RESERVED);

    hart.setRegister(11, 5);
    execute(CSRW_FRM);
    assertIllegal(FADD_S); // It uses the mode in frm.
    execute(FEQ_S); // It has no rounding mode.
    assertThat(hart.register(10)).isZero();
  }

  @Test
  void reading_and_comparing_leave_the_state_clean() {
    execute(FEQ_S);
    execute(CSRR_FCSR);
    hart.setRegister(10, DATA);
    execute(FSD);

    assertThat(isDirty()).isFalse();
  }

  @Test
  void a_raised_flag_makes_the_state_dirty() {
    setSingle(FA1, Float.intBitsToFloat(0x7F80_0001)); // Signaling.
    control.write(Csr.MSTATUS, CLEAN);

    execute(FEQ_S);

    assertThat(control.read(Csr.FFLAGS)).isEqualTo(16);
    assertThat(isDirty()).isTrue();
  }

  @Test
  void loads_and_stores_move_bits_unchanged() {
    ram.write(DATA, 8, 0x7FF0_0000_0000_0001L);

    execute(FLD);
    hart.setRegister(10, DATA + 8);
    execute(FSD);

    assertThat(ram.read(DATA + 8, 8)).isEqualTo(0x7FF0_0000_0000_0001L);
  }

  @Test
  void a_faulting_load_changes_nothing() {
    hart.setRegister(10, 0);

    execute(FLD);

    assertThat(control.read(Csr.MCAUSE)).isEqualTo(Trap.LOAD_ACCESS_FAULT);
    assertThat(isDirty()).isFalse();
  }

  @Test
  void the_control_register_has_three_views() {
    control.write(Csr.FCSR, 0xFFF);
    assertThat(control.read(Csr.FRM)).isEqualTo(7);
    assertThat(control.read(Csr.FFLAGS)).isEqualTo(31);

    control.write(Csr.FRM, 2);
    control.write(Csr.FFLAGS, 5);
    assertThat(control.read(Csr.FCSR)).isEqualTo(2 << 5 | 5);
  }
}
