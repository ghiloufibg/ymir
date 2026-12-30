package io.github.ghiloufibg.ymir.network;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.ByteBuffer;
import org.junit.jupiter.api.Test;

class DhcpServerTest {
  private static final int GUEST = 0x0A00_020F;
  private static final int GATEWAY = 0x0A00_0202;

  private static ByteBuffer request(final int... options) {
    final ByteBuffer request = ByteBuffer.allocate(240 + options.length);
    request.put(0, (byte) 1).putInt(4, 0x1234_5678).putInt(236, 0x6382_5363);
    for (int i = 0; i < options.length; i++) {
      request.put(240 + i, (byte) options[i]);
    }
    return request;
  }

  private static ByteBuffer answer(final ByteBuffer request) {
    return DhcpServer.answer(request).orElseThrow();
  }

  @Test
  void offers_the_only_address() {
    final ByteBuffer offer = answer(request(0, 53, 1, 1, 255));

    assertThat(offer.get(0)).isEqualTo((byte) 2);
    assertThat(offer.getInt(4)).isEqualTo(0x1234_5678);
    assertThat(offer.getInt(16)).isEqualTo(GUEST);
    assertThat(offer.get(242)).isEqualTo((byte) 2);
    assertThat(offer.get(243)).isEqualTo((byte) 54);
    assertThat(offer.getInt(245)).isEqualTo(GATEWAY);
  }

  @Test
  void confirms_the_address() {
    assertThat(answer(request(53, 1, 3, 50, 4, 10, 0, 2, 15, 255)).get(242)).isEqualTo((byte) 5);
    assertThat(answer(request(53, 1, 3).putInt(12, GUEST)).get(242)).isEqualTo((byte) 5);
  }

  @Test
  void refuses_any_other_address() {
    final ByteBuffer refusal = answer(request(53, 1, 3, 50, 4, 192, 168, 0, 9));

    assertThat(refusal.get(242)).isEqualTo((byte) 6);
    assertThat(refusal.getInt(16)).isZero();
    assertThat(answer(request(53, 1, 3).putInt(12, 7)).get(242)).isEqualTo((byte) 6);
  }

  @Test
  void ignores_what_it_cannot_answer() {
    assertThat(DhcpServer.answer(ByteBuffer.allocate(239))).isEmpty();
    assertThat(DhcpServer.answer(ByteBuffer.allocate(300))).isEmpty();
    assertThat(DhcpServer.answer(request())).isEmpty();
    assertThat(DhcpServer.answer(request(53, 200, 1))).isEmpty();
    assertThat(DhcpServer.answer(request(53, 1, 7))).isEmpty(); // Release.
    assertThat(DhcpServer.answer(request(53, 1, 3, 54, 4, 1, 2, 3, 4))).isEmpty();
  }
}
