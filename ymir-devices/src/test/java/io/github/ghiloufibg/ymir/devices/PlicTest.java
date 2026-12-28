package io.github.ghiloufibg.ymir.devices;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PlicTest {
  private static final long SUPERVISOR_ENABLE = 0x2080;
  private static final long SUPERVISOR_THRESHOLD = 0x20_1000;
  private static final long SUPERVISOR_CLAIM = 0x20_1004;

  private boolean machine;
  private boolean supervisor;
  private final Plic plic = new Plic(List.of(on -> machine = on, on -> supervisor = on));

  @BeforeEach
  void enableSourcesForTheSupervisor() {
    plic.write(4 * 1, 4, 1);
    plic.write(4 * 10, 4, 5);
    plic.write(SUPERVISOR_ENABLE, 4, 1 << 10 | 1 << 1);
  }

  @Test
  void an_interrupt_reaches_only_the_context_that_enabled_it() {
    plic.source(10).set(true);

    assertThat(supervisor).isTrue();
    assertThat(machine).isFalse();
    assertThat(plic.read(0x1000, 4)).isEqualTo(1 << 10);
  }

  @Test
  void a_claimed_source_stays_silent_until_completed() {
    plic.source(10).set(true);

    assertThat(plic.read(SUPERVISOR_CLAIM, 4)).isEqualTo(10);
    assertThat(supervisor).isFalse();
    assertThat(plic.read(SUPERVISOR_CLAIM, 4)).isZero();

    plic.write(SUPERVISOR_CLAIM, 4, 10);
    assertThat(supervisor).isTrue();
  }

  @Test
  void the_highest_priority_is_claimed_first() {
    plic.source(1).set(true);
    plic.source(10).set(true);

    assertThat(plic.read(SUPERVISOR_CLAIM, 4)).isEqualTo(10);
    assertThat(plic.read(SUPERVISOR_CLAIM, 4)).isEqualTo(1);
  }

  @Test
  void the_threshold_masks_lower_priorities() {
    plic.write(SUPERVISOR_THRESHOLD, 4, 1);
    plic.source(1).set(true);
    assertThat(supervisor).isFalse();

    plic.source(10).set(true);
    assertThat(supervisor).isTrue();
  }

  @Test
  void missing_registers_read_as_zero() {
    plic.write(0x2100, 4, -1);
    plic.write(0x20_2000, 4, -1);

    assertThat(plic.read(0x2100, 4)).isZero();
    assertThat(plic.read(0x20_2000, 4)).isZero();
    assertThat(plic.read(4 * 100, 4)).isZero();
  }
}
