package io.github.ghiloufibg.ymir.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.ghiloufibg.ymir.debugger.TraceComparison;
import io.github.ghiloufibg.ymir.machine.MachineConfiguration;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;

/** Every instruction of the official tests must do exactly what it does on Spike. */
class SpikeComparisonTest {
  private static final MachineConfiguration MACHINE =
      MachineConfiguration.deterministic().withRamSize(16L << 20);

  /**
   * Where the specification leaves a choice that Spike makes differently: it identifies itself in
   * marchid (mcsr), can switch C off in misa (ma_fetch), and drops reservations at arbitrary points
   * (lrsc). Ymir passes these tests, but with another trace.
   */
  private static final Set<String> LEGITIMATELY_DIFFERENT =
      Set.of("rv64mi-p-mcsr", "rv64mi-p-ma_fetch", "rv64ua-p-lrsc");

  @TempDir private Path directory;

  @TestFactory
  Stream<DynamicTest> traces() {
    return Fixtures.list("riscv-tests", "rv64").stream()
        .filter(program -> !LEGITIMATELY_DIFFERENT.contains(Fixtures.name(program)))
        .map(
            program ->
                DynamicTest.dynamicTest(Fixtures.name(program), () -> compareWithSpike(program)));
  }

  private void compareWithSpike(final Path program) throws IOException, InterruptedException {
    final List<String> actual = TestProgram.trace(program, MACHINE);
    final Path log = directory.resolve(Fixtures.name(program) + ".log");
    Spike.run("--log-commits", "--log=" + log, program.toString());
    try (Stream<String> expected = Files.lines(log)) {
      final var difference =
          TraceComparison.firstDifference(
              TraceComparison.from(expected.iterator(), 0x8000_0000L), actual.iterator());

      assertThat(actual).hasSizeGreaterThan(50);
      assertThat(difference).as(Fixtures.name(program)).isEmpty();
    }
    Files.delete(log);
  }

  @Test
  void two_runs_give_identical_traces() {
    final Path program = Fixtures.path("riscv-tests/rv64ui-v-add");

    assertThat(TestProgram.trace(program, MACHINE)).isEqualTo(TestProgram.trace(program, MACHINE));
  }
}
