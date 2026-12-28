package io.github.ghiloufibg.ymir.cpu;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.ghiloufibg.ymir.memory.Ram;
import io.github.ghiloufibg.ymir.memory.SystemBus;
import io.github.ghiloufibg.ymir.mmu.AddressTranslator;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PrivilegeTest {
  private static final long BASE = 0x8000_0000L;
  private static final long MACHINE_HANDLER = BASE + 0x100;
  private static final long SUPERVISOR_HANDLER = BASE + 0x200;
  private static final long INTERRUPT = 1L << 63;
  private static final int NOP = 0x0000_0013;
  private static final int ECALL = 0x0000_0073;
  private static final int WFI = 0x1050_0073;
  private static final int SRET = 0x1020_0073;
  private static final int MRET = 0x3020_0073;

  private final Ram ram = new Ram(BASE, 8192);
  private final Hart hart =
      new Hart(
          new SystemBus(ram, List.of()),
          ram,
          new AddressTranslator(ram, true),
          () -> 1234,
          BASE,
          Engine.REFERENCE);
  private final ControlRegisters control = hart.control();

  @BeforeEach
  void prepareHandlers() {
    control.write(Csr.MTVEC, MACHINE_HANDLER);
    control.write(Csr.STVEC, SUPERVISOR_HANDLER);
    control.write(0x3B0, -1); // pmpaddr0
    control.write(0x3A0, 0x1F); // pmpcfg0: everything allowed
    program(NOP, NOP, NOP);
  }

  @AfterEach
  void closeRam() {
    ram.close();
  }

  private void program(final int... instructions) {
    for (int i = 0; i < instructions.length; i++) {
      ram.write(BASE + 4L * i, 4, instructions[i]);
    }
  }

  private void enter(final int privilege, final long statusBits) {
    control.write(Csr.MSTATUS, (long) privilege << 11 | statusBits);
    control.write(Csr.MEPC, BASE);
    ram.write(BASE + 0x800, 4, MRET);
    hart.setPc(BASE + 0x800);
    hart.step();
    assertThat(control.privilege()).isEqualTo(privilege);
    assertThat(hart.pc()).isEqualTo(BASE);
  }

  private void raiseTimer(final int interrupt) {
    control.write(Csr.MIE, 1L << interrupt);
    control.setWired(interrupt, true);
  }

  private static int csrr(final int number) {
    return number << 20 | 0x2573; // csrr a0, number
  }

  @Test
  void machine_takes_a_timer_interrupt() {
    control.write(Csr.MSTATUS, 1 << 3);
    raiseTimer(Trap.MACHINE_TIMER);

    hart.step();

    assertThat(hart.pc()).isEqualTo(MACHINE_HANDLER);
    assertThat(control.read(Csr.MCAUSE)).isEqualTo(INTERRUPT | Trap.MACHINE_TIMER);
    assertThat(control.read(Csr.MEPC)).isEqualTo(BASE);
    assertThat(control.read(Csr.MSTATUS) & 0x1888).isEqualTo(0x1880); // MPP=M, MPIE, no MIE
  }

  @Test
  void supervisor_takes_a_delegated_timer_interrupt() {
    control.write(Csr.MIDELEG, 1 << Trap.SUPERVISOR_TIMER);
    enter(Privilege.SUPERVISOR, 1 << 1);
    raiseTimer(Trap.SUPERVISOR_TIMER);

    hart.step();

    assertThat(control.privilege()).isEqualTo(Privilege.SUPERVISOR);
    assertThat(hart.pc()).isEqualTo(SUPERVISOR_HANDLER);
    assertThat(control.read(Csr.SCAUSE)).isEqualTo(INTERRUPT | Trap.SUPERVISOR_TIMER);
    assertThat(control.read(Csr.SSTATUS) & 0x122).isEqualTo(0x120); // SPP=S, SPIE, no SIE
  }

  @Test
  void a_delegated_interrupt_never_reaches_machine_mode() {
    control.write(Csr.MIDELEG, 1 << Trap.SUPERVISOR_TIMER);
    control.write(Csr.MSTATUS, 1 << 3 | 1 << 1);
    raiseTimer(Trap.SUPERVISOR_TIMER);

    hart.step();

    assertThat(hart.pc()).isEqualTo(BASE + 4);
  }

  @Test
  void a_higher_mode_interrupt_ignores_the_lower_enable_bit() {
    enter(Privilege.USER, 0);
    raiseTimer(Trap.MACHINE_TIMER);

    hart.step();

    assertThat(hart.pc()).isEqualTo(MACHINE_HANDLER);
    assertThat(control.read(Csr.MSTATUS) >>> 11 & 3).isEqualTo(Privilege.USER);
  }

  @Test
  void interrupts_are_taken_in_priority_order() {
    control.write(Csr.MSTATUS, 1 << 3);
    control.write(Csr.MIE, -1);
    final int[] order = {11, 3, 7, 9, 1, 5};
    for (final int interrupt : order) {
      control.setWired(interrupt, true);
    }
    for (final int expected : order) {
      assertThat(control.interruptToTake()).isEqualTo(expected);
      control.setWired(expected, false);
    }
    assertThat(control.interruptToTake()).isEqualTo(Trap.NONE);
  }

  @Test
  void vectored_interrupts_jump_into_the_table() {
    control.write(Csr.MTVEC, MACHINE_HANDLER | 1);
    control.write(Csr.MSTATUS, 1 << 3);
    raiseTimer(Trap.MACHINE_TIMER);

    hart.step();

    assertThat(hart.pc()).isEqualTo(MACHINE_HANDLER + 4 * Trap.MACHINE_TIMER);
  }

  @ParameterizedTest
  @ValueSource(ints = {Privilege.USER, Privilege.SUPERVISOR, Privilege.MACHINE})
  void anEnvironmentCallNamesItsMode(final int privilege) {
    program(ECALL);
    enter(privilege, 0);

    hart.step();

    assertThat(control.read(Csr.MCAUSE)).isEqualTo(8 + privilege);
    assertThat(control.read(Csr.MEPC)).isEqualTo(BASE);
  }

  @Test
  void a_delegated_exception_goes_to_the_supervisor() {
    program(ECALL);
    control.write(Csr.MEDELEG, 1 << 8);
    enter(Privilege.USER, 0);

    hart.step();

    assertThat(control.privilege()).isEqualTo(Privilege.SUPERVISOR);
    assertThat(control.read(Csr.SCAUSE)).isEqualTo(8);
    assertThat(control.read(Csr.SEPC)).isEqualTo(BASE);
  }

  @Test
  void user_mode_cannot_read_supervisor_or_machine_registers() {
    assertIllegal(Privilege.USER, csrr(Csr.SSTATUS));
    assertIllegal(Privilege.USER, csrr(Csr.MSTATUS));
    assertIllegal(Privilege.USER, csrr(Csr.CYCLE));
  }

  @Test
  void supervisor_mode_cannot_read_machine_registers() {
    assertIllegal(Privilege.SUPERVISOR, csrr(Csr.MSTATUS));
    assertIllegal(Privilege.SUPERVISOR, csrr(Csr.TIME));
  }

  @Test
  void no_mode_can_use_missing_registers_or_write_read_only_ones() {
    assertIllegal(Privilege.MACHINE, csrr(0x7C0));
    assertIllegal(Privilege.MACHINE, csrr(0x3A1));
    assertIllegal(Privilege.MACHINE, csrr(Csr.MHARTID) & ~0x7000 | 0x1000); // csrw mhartid
  }

  private void assertIllegal(final int privilege, final int instruction) {
    program(instruction);
    enter(privilege, 0);

    hart.step();

    assertThat(control.read(Csr.MCAUSE)).isEqualTo(Trap.ILLEGAL_INSTRUCTION);
    assertThat(control.read(Csr.MTVAL)).isEqualTo(Integer.toUnsignedLong(instruction));
    assertThat(control.read(Csr.MEPC)).isEqualTo(BASE);
  }

  @Test
  void user_mode_cannot_use_privileged_instructions() {
    assertIllegal(Privilege.USER, SRET);
    assertIllegal(Privilege.USER, MRET);
    assertIllegal(Privilege.USER, WFI);
    assertIllegal(Privilege.SUPERVISOR, MRET);
  }

  @Test
  void counters_are_readable_once_enabled() {
    control.write(Csr.MCOUNTEREN, 2);
    control.write(Csr.SCOUNTEREN, 2);
    program(csrr(Csr.TIME));
    enter(Privilege.USER, 0);

    hart.step();

    assertThat(hart.register(10)).isEqualTo(1234);
  }

  @Test
  void unmapped_memory_is_an_access_fault() {
    program(0x0000_3503, 0x00B0_3023); // ld a0, 0(zero); sd a1, 0(zero)

    hart.step();
    assertThat(control.read(Csr.MCAUSE)).isEqualTo(Trap.LOAD_ACCESS_FAULT);

    hart.setPc(BASE + 4);
    hart.step();
    assertThat(control.read(Csr.MCAUSE)).isEqualTo(Trap.STORE_ACCESS_FAULT);

    hart.setPc(0x4000);
    hart.step();
    assertThat(control.read(Csr.MCAUSE)).isEqualTo(Trap.INSTRUCTION_ACCESS_FAULT);
    assertThat(control.read(Csr.MTVAL)).isEqualTo(0x4000);
  }

  @Test
  void misaligned_atomics_trap_but_misaligned_loads_do_not() {
    program(0x0005_B503, 0x00C5_B52F, 0x1005_B52F); // ld a0,(a1); amoadd.d a0,a2,(a1); lr.d
    hart.setRegister(11, BASE + 0x401);

    hart.step();
    assertThat(hart.pc()).isEqualTo(BASE + 4);

    hart.step();
    assertThat(control.read(Csr.MCAUSE)).isEqualTo(Trap.STORE_MISALIGNED);
    assertThat(control.read(Csr.MTVAL)).isEqualTo(BASE + 0x401);

    hart.setPc(BASE + 8);
    hart.step();
    assertThat(control.read(Csr.MCAUSE)).isEqualTo(Trap.LOAD_MISALIGNED);
  }

  @Test
  void a_store_that_faults_on_its_second_page_writes_nothing() {
    program(0x00C5_B023); // sd a2, 0(a1)
    final long lastWord = BASE + 8192 - 4;
    hart.setRegister(11, lastWord);
    hart.setRegister(12, -1);

    hart.step();

    assertThat(control.read(Csr.MCAUSE)).isEqualTo(Trap.STORE_ACCESS_FAULT);
    assertThat(control.read(Csr.MTVAL)).isEqualTo(BASE + 8192);
    assertThat(ram.read(lastWord, 4)).isZero();
  }

  @Test
  void wfi_waits_for_an_enabled_interrupt_even_if_masked() {
    program(WFI);

    hart.step();
    assertThat(hart.isWaiting()).isTrue();
    assertThat(control.hasPendingInterrupt()).isFalse();

    raiseTimer(Trap.MACHINE_TIMER);
    assertThat(control.hasPendingInterrupt()).isTrue();
  }

  @Test
  void setting_a_bit_of_mip_does_not_latch_device_interrupts() {
    control.setWired(Trap.SUPERVISOR_EXTERNAL, true);
    program(0x3440_E073); // csrsi mip, 1

    hart.step();
    control.setWired(Trap.SUPERVISOR_EXTERNAL, false);

    assertThat(control.read(Csr.MIP)).isZero();
  }
}
