package io.github.ghiloufibg.ymir.console;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import org.junit.jupiter.api.Test;

class GuestOutputTest {
  private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
  private final GuestOutput output = new GuestOutput(new PrintStream(bytes));
  private int actions;

  private void print(final String text) {
    text.chars().forEach(output);
  }

  @Test
  void passes_bytes_on_unchanged() {
    output.accept(0xE9);

    assertThat(bytes.toByteArray()).containsExactly(0xE9);
  }

  @Test
  void acts_once_when_the_text_appears() {
    output.expect("aab", () -> actions++);

    print("aa");
    assertThat(output.found()).isFalse();
    print("ab aab");

    assertThat(output.found()).isTrue();
    assertThat(actions).isEqualTo(1);
  }
}
