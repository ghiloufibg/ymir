package io.github.ghiloufibg.ymir.devices;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class UartTest {
  private final StringBuilder output = new StringBuilder();
  private boolean interrupt;
  private final Uart uart = new Uart(value -> output.append((char) value), on -> interrupt = on);

  private void type(final String text) {
    text.chars().forEach(value -> uart.receive((byte) value));
    uart.update();
  }

  @Test
  void prints_what_the_guest_transmits() {
    uart.write(0, 1, 'h');
    uart.write(0, 1, 'i');

    assertThat(output).hasToString("hi");
    assertThat(uart.read(5, 1) & 0x20).isNotZero();
  }

  @Test
  void typed_bytes_arrive_in_order_and_interrupt() {
    uart.write(1, 1, 1);
    type("ab");

    assertThat(interrupt).isTrue();
    assertThat(uart.read(2, 1) & 0xF).isEqualTo(4);
    assertThat(uart.read(0, 1)).isEqualTo('a');
    assertThat(uart.read(0, 1)).isEqualTo('b');
    assertThat(interrupt).isFalse();
    assertThat(uart.read(5, 1) & 1).isZero();
  }

  @Test
  void input_beyond_the_fifo_is_not_lost() {
    final String text = "a line much longer than sixteen characters";
    type(text);

    final StringBuilder received = new StringBuilder();
    while ((uart.read(5, 1) & 1) != 0) {
      received.append((char) uart.read(0, 1));
    }

    assertThat(received).hasToString(text);
  }

  @Test
  void reading_the_identification_acknowledges_the_transmit_interrupt() {
    uart.write(1, 1, 2);
    assertThat(interrupt).isTrue();

    assertThat(uart.read(2, 1) & 0xF).isEqualTo(2);
    assertThat(interrupt).isFalse();
    assertThat(uart.read(2, 1) & 0xF).isEqualTo(1);

    uart.write(0, 1, 'x');
    assertThat(interrupt).isTrue();
  }

  @Test
  void the_divisor_shares_addresses_with_the_data() {
    uart.write(3, 1, 0x83);
    uart.write(0, 1, 0x12);
    uart.write(1, 1, 0x34);
    assertThat(uart.read(0, 1)).isEqualTo(0x12);
    assertThat(uart.read(1, 1)).isEqualTo(0x34);

    uart.write(3, 1, 0x03);
    assertThat(uart.read(1, 1)).isZero();
    assertThat(output).isEmpty();
  }

  @Test
  void loopback_returns_data_and_modem_lines() {
    uart.write(4, 1, 0x1A);

    uart.write(0, 1, 'z');

    assertThat(uart.read(6, 1)).isEqualTo(0x90);
    assertThat(uart.read(0, 1)).isEqualTo('z');
    assertThat(output).isEmpty();
  }
}
