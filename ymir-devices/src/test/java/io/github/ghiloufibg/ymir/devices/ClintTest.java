package io.github.ghiloufibg.ymir.devices;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ClintTest {
  private long now = 100;
  private boolean software;
  private boolean timer;
  private final Clint clint = new Clint(() -> now, on -> software = on, on -> timer = on);

  @Test
  void the_timer_fires_when_time_reaches_the_comparison() {
    clint.write(0x4000, 8, 150);
    assertThat(timer).isFalse();
    assertThat(clint.ticksUntilTimer()).isEqualTo(50);

    now = 150;
    clint.update();
    assertThat(timer).isTrue();

    clint.write(0x4000, 8, 151);
    assertThat(timer).isFalse();
  }

  @Test
  void there_is_no_timer_after_reset() {
    clint.update();

    assertThat(timer).isFalse();
    assertThat(clint.ticksUntilTimer()).isEqualTo(Long.MAX_VALUE);
  }

  @Test
  void registers_can_be_accessed_by_halves() {
    clint.write(0x4000, 4, 0x5566_7788L);
    clint.write(0x4004, 4, 0x1122_3344L);

    assertThat(clint.read(0x4000, 8)).isEqualTo(0x1122_3344_5566_7788L);
    assertThat(clint.read(0x4004, 4)).isEqualTo(0x1122_3344L);
  }

  @Test
  void time_can_be_set() {
    clint.write(0xBFF8, 8, 5000);
    now += 7;

    assertThat(clint.read(0xBFF8, 8)).isEqualTo(5007);
  }

  @Test
  void the_software_interrupt_follows_its_register() {
    clint.write(0, 4, 1);
    assertThat(software).isTrue();
    assertThat(clint.read(0, 4)).isEqualTo(1);

    clint.write(0, 4, 0);
    assertThat(software).isFalse();
  }
}
