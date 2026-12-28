package io.github.ghiloufibg.ymir.machine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.ghiloufibg.ymir.core.YmirConfigurationException;
import io.github.ghiloufibg.ymir.core.YmirImageException;
import io.github.ghiloufibg.ymir.cpu.Csr;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MachineTest {
  private static final long BASE = 0x8000_0000L;
  private static final int WFI = 0x1050_0073;
  private static final int NOP = 0x0000_0013;
  private static final int LOOP = 0x0000_006F;
  private static final int STORE_A1_AT_A0 = 0x00B5_2023; // sw a1, 0(a0)

  private static final MachineConfiguration SMALL =
      MachineConfiguration.deterministic().withRamSize(8L << 20);

  @TempDir private Path directory;
  private final StringBuilder console = new StringBuilder();
  private Machine machine = machine(SMALL);

  private Machine machine(final MachineConfiguration configuration) {
    return new Machine(configuration, value -> console.append((char) value), Optional.empty());
  }

  @AfterEach
  void closeMachine() {
    machine.close();
  }

  private void program(final int... instructions) {
    for (int i = 0; i < instructions.length; i++) {
      machine.ram().write(BASE + 4L * i, 4, instructions[i]);
    }
  }

  private void prepareStore(final long address, final long value) {
    machine.hart().setRegister(10, address);
    machine.hart().setRegister(11, value);
  }

  private void wakeWithTimerAt(final long time) {
    machine.bus().write(0x0200_4000L, 8, time);
    machine.hart().control().write(Csr.MIE, 1 << 7);
  }

  @Test
  void the_guest_powers_the_machine_off() {
    program(STORE_A1_AT_A0);
    prepareStore(0x10_0000, 0x5555);

    assertThat(machine.run(1000)).isEqualTo(StopReason.POWER_OFF);
    assertThat(machine.step()).contains(StopReason.POWER_OFF);
  }

  @Test
  void the_guest_reports_a_failure_code() {
    program(STORE_A1_AT_A0);
    prepareStore(0x10_0000, 0x2A_3333);

    assertThat(machine.run(1000)).isEqualTo(StopReason.FAILURE);
    assertThat(machine.failureCode()).isEqualTo(42);
  }

  @Test
  void the_guest_asks_for_a_reset() {
    program(STORE_A1_AT_A0);
    prepareStore(0x10_0000, 0x7777);

    assertThat(machine.run(1000)).isEqualTo(StopReason.RESET);
  }

  @Test
  void an_endless_loop_ends_exactly_at_the_limit() {
    program(LOOP);

    assertThat(machine.run(123_457)).isEqualTo(StopReason.CYCLE_LIMIT);
    assertThat(machine.hart().control().cycles()).isEqualTo(123_457);
  }

  @Test
  void waiting_without_any_possible_interrupt_is_reported() {
    program(WFI);

    assertThat(machine.run(Long.MAX_VALUE)).isEqualTo(StopReason.IDLE);
  }

  @Test
  void deterministic_time_skips_ahead_while_waiting() {
    program(WFI, LOOP);
    wakeWithTimerAt(1_000_000_000L);

    assertThat(machine.run(100)).isEqualTo(StopReason.CYCLE_LIMIT);
    assertThat(machine.hart().pc()).isEqualTo(BASE + 4);
    assertThat(machine.bus().read(0x0200_BFF8L, 8)).isBetween(1_000_000_000L, 1_000_000_010L);
  }

  @Test
  void a_timer_interrupt_arrives_at_its_exact_cycle() {
    program(NOP, LOOP);
    machine.hart().control().write(Csr.MTVEC, BASE + 0x100);
    machine.hart().control().write(Csr.MSTATUS, 1 << 3);
    machine.ram().write(BASE + 0x100, 4, LOOP);
    wakeWithTimerAt(50);

    machine.run(500);
    assertThat(machine.hart().pc()).isEqualTo(BASE + 4);
    machine.run(1);
    assertThat(machine.hart().pc()).isEqualTo(BASE + 0x100);
  }

  @Test
  void real_time_follows_the_host_and_sleeps_while_waiting() {
    machine.close();
    machine = machine(SMALL.withClockMode(ClockMode.REAL_TIME));
    program(WFI, LOOP);
    final long start = System.nanoTime();
    wakeWithTimerAt(machine.bus().read(0x0200_BFF8L, 8) + 500_000);

    machine.run(100);

    assertThat(System.nanoTime() - start).isGreaterThan(49_000_000L);
    assertThat(machine.hart().pc()).isEqualTo(BASE + 4);
  }

  @Test
  void rejects_an_unreasonable_memory_size() {
    assertThatThrownBy(() -> SMALL.withRamSize(1000))
        .isInstanceOf(YmirConfigurationException.class)
        .hasMessageContaining("RAM must be between");
  }

  @Test
  void reports_unusable_boot_images() throws IOException {
    final Path empty = Files.createFile(directory.resolve("empty"));
    final Path small = Files.write(directory.resolve("small"), new byte[16]);
    final Path large = Files.write(directory.resolve("large"), new byte[7 << 20]);
    final Path missing = directory.resolve("missing");

    assertBootFails(missing, small, Optional.empty(), "Firmware not found");
    assertBootFails(small, empty, Optional.empty(), "Kernel is empty");
    assertBootFails(large, small, Optional.empty(), "Firmware does not fit");
    assertBootFails(small, large, Optional.empty(), "Kernel does not fit");
    assertBootFails(small, small, Optional.of(large), "Initial RAM disk does not fit");
  }

  private void assertBootFails(
      final Path firmware, final Path kernel, final Optional<Path> initrd, final String message) {
    final BootImages images = new BootImages(firmware, kernel, initrd, "");
    assertThatThrownBy(() -> BootLoader.load(machine, SMALL, images))
        .isInstanceOf(YmirImageException.class)
        .hasMessageContaining(message);
  }
}
