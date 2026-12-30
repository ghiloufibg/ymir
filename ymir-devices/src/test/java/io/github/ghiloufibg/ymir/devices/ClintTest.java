package io.github.ghiloufibg.ymir.devices;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class ClintTest {
  private long now = 100;
  private boolean software;
  private boolean timer;
  private boolean otherSoftware;
  private boolean otherTimer;
  private final Clint clint =
      new Clint(
          () -> now,
          List.of(on -> software = on, on -> otherSoftware = on),
          List.of(on -> timer = on, on -> otherTimer = on));

  @Test
  void the_timer_fires_when_time_reaches_the_comparison() {
    clint.write(0x4000, 8, 150);
    assertThat(timer).isFalse();
    assertThat(clint.update()).isEqualTo(50);

    now = 150;
    assertThat(clint.update()).isEqualTo(Long.MAX_VALUE); // It is not the next one any more.
    assertThat(timer).isTrue();

    clint.write(0x4000, 8, 151);
    assertThat(timer).isFalse();
  }

  @Test
  void there_is_no_timer_after_reset() {
    assertThat(clint.update()).isEqualTo(Long.MAX_VALUE);
    assertThat(timer).isFalse();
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
  void every_hart_has_its_own_timer() {
    clint.write(0x4000, 8, 300);
    clint.write(0x4008, 8, 200);
    assertThat(clint.update()).isEqualTo(100);

    now = 250;
    assertThat(clint.update()).isEqualTo(50);
    assertThat(timer).isFalse();
    assertThat(otherTimer).isTrue();
    assertThat(clint.read(0x4008, 8)).isEqualTo(200);

    clint.write(0x4008, 8, 400);
    assertThat(otherTimer).isFalse();
    assertThat(clint.update()).isEqualTo(50); // The first of the two, whatever their order.
  }

  @Test
  void every_hart_has_its_own_software_interrupt() {
    clint.write(4, 4, 1);

    assertThat(software).isFalse();
    assertThat(otherSoftware).isTrue();
    assertThat(clint.read(0, 4)).isZero();
    assertThat(clint.read(4, 4)).isEqualTo(1);

    clint.write(0, 8, 1); // Both at once.
    assertThat(software).isTrue();
    assertThat(otherSoftware).isFalse();
    assertThat(clint.read(0, 8)).isEqualTo(1);
  }

  @Test
  void registers_of_missing_harts_read_as_zero_and_ignore_writes() {
    clint.write(8, 4, 1);
    clint.write(0x4010, 8, 1);

    assertThat(clint.read(8, 4)).isZero();
    assertThat(clint.read(0x4010, 8)).isZero();
    assertThat(clint.update()).isEqualTo(Long.MAX_VALUE);
    assertThat(timer || otherTimer || software || otherSoftware).isFalse();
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
