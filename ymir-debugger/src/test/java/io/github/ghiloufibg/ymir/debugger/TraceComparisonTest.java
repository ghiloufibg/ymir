package io.github.ghiloufibg.ymir.debugger;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class TraceComparisonTest {
  private static final String FIRST = "core   0: 3 0x0000000080000000 (0x4081) x1  0x00";
  private static final String SECOND = "core   0: 3 0x0000000080000002 (0x4101) x2  0x00";

  @Test
  void equal_traces_have_no_difference() {
    assertThat(
            TraceComparison.firstDifference(
                List.of(FIRST, SECOND).iterator(), List.of(FIRST, SECOND).iterator()))
        .isEmpty();
  }

  @Test
  void the_first_difference_comes_with_its_context() {
    final var difference =
        TraceComparison.firstDifference(
            List.of(FIRST, SECOND).iterator(), List.of(FIRST, "other").iterator());

    assertThat(difference)
        .contains(new TraceComparison.Difference(2, List.of(FIRST), SECOND, "other"));
  }

  @Test
  void control_register_writes_are_ignored() {
    assertThat(
            TraceComparison.firstDifference(
                List.of(FIRST + " c768_mstatus 0x0000000000000008").iterator(),
                List.of(FIRST).iterator()))
        .isEmpty();
  }

  @Test
  void the_boot_rom_is_skipped() {
    final var trace = TraceComparison.from(List.of("rom", FIRST, SECOND).iterator(), 0x8000_0000L);

    assertThat(trace).toIterable().containsExactly(FIRST, SECOND);
  }
}
