package io.github.ghiloufibg.ymir.tests;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.ghiloufibg.ymir.machine.MachineConfiguration;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/** The official riscv-tests, on bare physical memory (p) and with paging (v). */
class RiscvTestsTest {
  private static final MachineConfiguration MACHINE =
      MachineConfiguration.deterministic().withRamSize(16L << 20);

  private static Stream<DynamicTest> programs(
      final MachineConfiguration configuration, final String... prefixes) {
    return Fixtures.list("riscv-tests", prefixes).stream()
        .map(
            program ->
                DynamicTest.dynamicTest(
                    Fixtures.name(program), () -> TestProgram.run(program, configuration)));
  }

  @TestFactory
  Stream<DynamicTest> userInstructions() {
    return programs(MACHINE, "rv64ui-p", "rv64um-p", "rv64ua-p", "rv64uc-p");
  }

  @TestFactory
  Stream<DynamicTest> floatingPoint() {
    return programs(MACHINE, "rv64uf", "rv64ud");
  }

  @TestFactory
  Stream<DynamicTest> machineAndSupervisorModes() {
    return programs(MACHINE, "rv64mi-p", "rv64si-p");
  }

  @TestFactory
  Stream<DynamicTest> paging() {
    return programs(MACHINE, "rv64ui-v", "rv64um-v", "rv64ua-v", "rv64uc-v");
  }

  @TestFactory
  Stream<DynamicTest> pagingWithoutTlb() {
    return programs(MACHINE.withTlb(false), "rv64si-p", "rv64ui-v", "rv64ua-v");
  }

  @Test
  void the_whole_suite_is_present() {
    final List<Path> programs = Fixtures.list("riscv-tests", "rv64");

    assertThat(programs).hasSize(246);
  }

  @Test
  void a_program_that_never_finishes_is_reported() {
    final Path program = Fixtures.path("riscv-tests/rv64ui-p-add");

    assertThatThrownBy(() -> TestProgram.run(program, MACHINE, machine -> {}, ram -> {}, 1))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("rv64ui-p-add did not finish within 1 cycles, now at pc 0x8");
  }
}
