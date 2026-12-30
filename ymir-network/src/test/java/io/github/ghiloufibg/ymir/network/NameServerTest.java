package io.github.ghiloufibg.ymir.network;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

class NameServerTest {
  private static final int ADDRESS = 1;
  private static final int ADDRESS_6 = 28;

  private final NameServer server = new NameServer(NameServerTest::resolve);

  private static InetAddress[] resolve(final String name) throws UnknownHostException {
    return switch (name) {
      case "www.example" ->
          new InetAddress[] {
            InetAddress.getByName("2001:db8::1"),
            InetAddress.getByName("192.0.2.1"),
            InetAddress.getByName("192.0.2.2")
          };
      case "many.example" -> {
        final InetAddress[] all = new InetAddress[200];
        Arrays.fill(all, InetAddress.getByName("192.0.2.3"));
        yield all;
      }
      default -> throw new UnknownHostException(name);
    };
  }

  private static ByteBuffer query(final String name, final int type) {
    final ByteBuffer query = ByteBuffer.allocate(512);
    query.putShort((short) 0x4242).putShort((short) 0x0100).putShort((short) 1).position(12);
    for (final String label : name.split("\\.")) {
      query.put((byte) label.length()).put(label.getBytes(StandardCharsets.ISO_8859_1));
    }
    return query.put((byte) 0).putShort((short) type).putShort((short) 1).flip();
  }

  private ByteBuffer answer(final String name, final int type) {
    return server.answer(query(name, type)).orElseThrow();
  }

  @Test
  void answers_with_the_addresses_of_the_host() {
    final ByteBuffer answer = answer("www.example", ADDRESS);

    assertThat(answer.getShort(0)).isEqualTo((short) 0x4242);
    assertThat(answer.getShort(2)).isEqualTo((short) 0x8180);
    assertThat(answer.getShort(6)).isEqualTo((short) 2);
    assertThat(answer.remaining()).isEqualTo(12 + 17 + 2 * 16);
    assertThat(answer.getInt(12 + 17 + 12)).isEqualTo(0xC000_0201);
    assertThat(answer.getInt(12 + 17 + 28)).isEqualTo(0xC000_0202);
  }

  @Test
  void a_long_answer_is_shortened() {
    final ByteBuffer answer = answer("many.example", ADDRESS);

    assertThat(answer.remaining()).isBetween(490, 512);
    assertThat(answer.remaining()).isEqualTo(12 + 18 + 16 * answer.getShort(6));
  }

  @Test
  void an_unknown_name_does_not_exist() {
    for (final String name : new String[] {"none.example", "bad\0name", "[::1]"}) {
      final ByteBuffer answer = answer(name, ADDRESS);
      assertThat(answer.getShort(2) & 0xF).as(name).isEqualTo(3);
      assertThat(answer.getShort(6)).isZero();
    }
  }

  @Test
  void other_questions_have_no_answer() {
    final ByteBuffer answer = answer("www.example", ADDRESS_6);

    assertThat(answer.getShort(2) & 0xF).isZero();
    assertThat(answer.getShort(6)).isZero();
  }

  @Test
  void malformed_queries_are_ignored() {
    final ByteBuffer query = query("www.example", ADDRESS);
    for (int size = 0; size < query.limit(); size++) {
      assertThat(server.answer(query.slice(0, size))).as("%d bytes", size).isEmpty();
    }
    assertThat(server.answer(query("www.example", ADDRESS).put(12, (byte) 0xC0))).isEmpty();
    assertThat(server.answer(query("www.example", ADDRESS).put(2, (byte) 0x80))).isEmpty();
    assertThat(server.answer(query("www.example", ADDRESS).putShort(4, (short) 2))).isEmpty();
  }
}
