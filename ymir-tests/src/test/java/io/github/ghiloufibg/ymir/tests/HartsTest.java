package io.github.ghiloufibg.ymir.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.ghiloufibg.ymir.cpu.Csr;
import io.github.ghiloufibg.ymir.cpu.Engine;
import io.github.ghiloufibg.ymir.cpu.Hart;
import io.github.ghiloufibg.ymir.machine.Machine;
import io.github.ghiloufibg.ymir.machine.MachineConfiguration;
import io.github.ghiloufibg.ymir.machine.StopReason;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** Several harts in one machine, with programs in machine code. */
class HartsTest {
  private static final long CODE = 0x8000_0000L;
  private static final long DATA = CODE + 0x1_0000;
  private static final long CLINT = 0x0200_0000L;
  private static final int A0 = 10;
  private static final int A1 = 11;
  private static final int A3 = 13;
  private static final int A4 = 14;

  private static final int NOP = 0x0000_0013;
  private static final int LOOP = 0x0000_006F;
  private static final int WFI = 0x1050_0073;
  private static final int PAUSE = 0x0100_000F;
  private static final int LOAD_RESERVED = 0x1005_362F; // lr.d a2, (a0)
  private static final int STORE_CONDITIONAL = 0x18C5_36AF; // sc.d a3, a2, (a0)
  private static final int STORE = 0x00B5_3023; // sd a1, 0(a0)
  private static final int STORE_WORD = 0x00B5_2023; // sw a1, 0(a0)

  private static final MachineConfiguration SMALL =
      MachineConfiguration.deterministic().withRamSize(16L << 20);

  private Machine machine = machine(SMALL.withHarts(2));

  private static Machine machine(final MachineConfiguration configuration) {
    return new Machine(configuration, value -> {}, Optional.empty());
  }

  @AfterEach
  void closeMachine() {
    machine.close();
  }

  private Hart hart(final int id) {
    return machine.harts().get(id);
  }

  /** Every hart gets its own program. */
  private void program(final int id, final int... instructions) {
    final long address = CODE + 0x1000L * id;
    for (int i = 0; i < instructions.length; i++) {
      machine.ram().write(address + 4L * i, 4, instructions[i]);
    }
    hart(id).setPc(address);
  }

  private long offset(final int id) {
    return hart(id).pc() - (CODE + 0x1000L * id);
  }

  @Test
  void every_hart_knows_its_number() {
    for (final Hart hart : machine.harts()) {
      assertThat(hart.control().read(Csr.MHARTID)).isEqualTo(hart.id());
    }
    assertThat(machine.harts()).extracting(Hart::id).containsExactly(0, 1);
  }

  @Test
  void busy_harts_get_the_same_time() {
    program(0, LOOP);
    program(1, LOOP);

    assertThat(machine.run(1_000_000)).isEqualTo(StopReason.CYCLE_LIMIT);

    assertThat(machine.cycles()).isEqualTo(1_000_000);
    assertThat(hart(0).control().cycles()).isEqualTo(500_000);
    assertThat(hart(1).control().cycles()).isEqualTo(500_000);
  }

  @Test
  void a_sleeping_hart_takes_no_time() {
    program(0, WFI);
    program(1, LOOP);

    machine.run(1_000_000);

    assertThat(hart(0).control().cycles()).isEqualTo(1);
    assertThat(hart(1).control().cycles()).isEqualTo(999_999);
  }

  @Test
  void the_machine_is_idle_only_when_all_harts_sleep() {
    program(0, WFI);
    program(1, NOP, NOP, WFI);

    assertThat(machine.run(1000)).isEqualTo(StopReason.IDLE);
    assertThat(offset(1)).isEqualTo(12);
  }

  @Test
  void every_hart_wakes_up_with_its_own_timer() {
    program(0, WFI, LOOP);
    program(1, WFI, WFI);
    machine.bus().write(CLINT + 0x4000, 8, 2_000_000);
    machine.bus().write(CLINT + 0x4008, 8, 1_000_000);
    hart(0).control().write(Csr.MIE, 1 << 7);
    hart(1).control().write(Csr.MIE, 1 << 7);

    machine.run(3); // One for each WFI: the timer of hart 1 stays due, so it sleeps no more.

    assertThat(offset(0)).isEqualTo(4);
    assertThat(hart(0).isWaiting()).isTrue();
    assertThat(offset(1)).isEqualTo(8);
    assertThat(machine.bus().read(CLINT + 0xBFF8, 8)).isBetween(1_000_000L, 1_000_100L);
  }

  /** Long before the turn of the sender would have ended. */
  @Test
  void a_software_interrupt_wakes_another_hart_at_once() {
    program(0, NOP, STORE_WORD, LOOP);
    hart(0).setRegister(A0, CLINT + 4);
    hart(0).setRegister(A1, 1);
    program(1, WFI, NOP, LOOP);
    hart(1).control().write(Csr.MIE, 1 << 3);
    machine.run(1);
    machine.bus().write(CLINT + 4, 4, 0);
    hart(1).step();
    assertThat(hart(1).isWaiting()).isTrue();

    machine.run(3);

    assertThat(offset(1)).isEqualTo(8);
  }

  @Test
  void pause_lets_the_other_harts_run() {
    program(0, NOP, PAUSE, LOOP);
    program(1, NOP, LOOP);

    machine.run(4);

    assertThat(offset(0)).isEqualTo(8);
    assertThat(offset(1)).isEqualTo(4);
  }

  @Test
  void pause_does_nothing_for_a_single_hart() {
    machine.close();
    machine = machine(SMALL);
    program(0, PAUSE, NOP, LOOP);

    machine.run(2);

    assertThat(offset(0)).isEqualTo(8);
  }

  @ParameterizedTest
  @EnumSource
  void aStoreOfAnotherHartBreaksAReservation(final Engine engine) {
    machine.close();
    machine = machine(SMALL.withHarts(2).withEngine(engine));
    machine.ram().write(DATA, 8, 5);
    program(0, LOAD_RESERVED, PAUSE, STORE_CONDITIONAL, WFI);
    program(1, STORE, WFI);
    hart(0).setRegister(A0, DATA);
    hart(1).setRegister(A0, DATA);
    hart(1).setRegister(A1, 5); // Even if the value stays the same.

    machine.run(1000);

    assertThat(hart(0).register(A3)).isEqualTo(1);
  }

  /** The turns end at different points of the loop, between the two instructions too. */
  @ParameterizedTest
  @EnumSource
  void countingTogetherLosesNothing(final Engine engine) {
    machine.close();
    machine = machine(SMALL.withHarts(8).withEngine(engine));
    final int count = 20_000;
    for (final Hart hart : machine.harts()) {
      program(
          hart.id(),
          LOAD_RESERVED,
          0x0016_0613, // addi a2, a2, 1
          STORE_CONDITIONAL,
          0xFE06_9AE3, // bnez a3, . - 12
          0xFFF7_0713, // addi a4, a4, -1
          0xFE07_16E3, // bnez a4, . - 20
          WFI);
      hart.setRegister(A0, DATA);
      hart.setRegister(A4, count);
    }

    assertThat(machine.run(Long.MAX_VALUE)).isEqualTo(StopReason.IDLE);

    assertThat(machine.ram().read(DATA, 8)).isEqualTo(8 * count);
  }

  /** Who runs when must not depend on the engine, nor on running step by step. */
  @ParameterizedTest
  @EnumSource(names = {"INTERPRETER", "EAGER_COMPILER"})
  void allEnginesTakeTheSameTurns(final Engine engine) {
    for (int seed = 0; seed < 40; seed++) {
      final MachineConfiguration four = SMALL.withHarts(4);
      try (Machine tested = machine(four.withEngine(engine));
          Machine stepped = machine(four.withEngine(Engine.REFERENCE))) {
        RandomProgram.loadForManyHarts(tested, seed);
        RandomProgram.loadForManyHarts(stepped, seed);
        for (int i = 0; i < 40; i++) {
          final int cycles = 1 + i * 997 % 6101;
          final StopReason reason = tested.run(cycles);
          stepUntil(stepped, stepped.cycles() + cycles);
          assertSame(tested, stepped, "seed " + seed);
          if (reason == StopReason.IDLE) {
            break;
          }
        }
        EngineTest.compareMemory(tested.ram(), stepped.ram());
      }
    }
  }

  static void stepUntil(final Machine machine, final long cycles) {
    Optional<StopReason> reason = Optional.empty();
    while (machine.cycles() < cycles && reason.isEmpty()) {
      reason = machine.step();
    }
  }

  static void assertSame(final Machine actual, final Machine expected, final String description) {
    assertThat(actual.hart().id()).as(description).isEqualTo(expected.hart().id());
    for (int id = 0; id < expected.harts().size(); id++) {
      assertThat(EngineTest.state(actual.harts().get(id)))
          .as(description + ", hart " + id)
          .isEqualTo(EngineTest.state(expected.harts().get(id)));
    }
  }
}
