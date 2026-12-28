package io.github.ghiloufibg.ymir.console;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.ghiloufibg.ymir.console.EscapeFilter.Action;
import org.junit.jupiter.api.Test;

class EscapeFilterTest {
  private static final byte CTRL_A = 1;
  private static final byte CTRL_C = 3;

  private final EscapeFilter filter = new EscapeFilter();

  @Test
  void ordinary_keys_go_to_the_guest() {
    assertThat(filter.accept((byte) 'x')).isEqualTo(Action.SEND);
    assertThat(filter.accept(CTRL_C)).isEqualTo(Action.SEND);
  }

  @Test
  void ctrl_a_x_quits() {
    assertThat(filter.accept(CTRL_A)).isEqualTo(Action.IGNORE);
    assertThat(filter.accept((byte) 'x')).isEqualTo(Action.QUIT);
  }

  @Test
  void ctrl_a_s_saves() {
    filter.accept(CTRL_A);

    assertThat(filter.accept((byte) 's')).isEqualTo(Action.SAVE);
    assertThat(filter.accept((byte) 's')).isEqualTo(Action.SEND);
  }

  @Test
  void ctrl_a_twice_sends_one() {
    filter.accept(CTRL_A);

    assertThat(filter.accept(CTRL_A)).isEqualTo(Action.SEND);
    assertThat(filter.accept((byte) 'x')).isEqualTo(Action.SEND);
  }

  @Test
  void an_unknown_escape_is_dropped() {
    filter.accept(CTRL_A);

    assertThat(filter.accept((byte) 'q')).isEqualTo(Action.IGNORE);
    assertThat(filter.accept((byte) 'q')).isEqualTo(Action.SEND);
  }
}
