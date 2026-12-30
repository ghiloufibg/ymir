package io.github.ghiloufibg.ymir.network;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Answers DNS queries for IPv4 addresses with what the host finds (RFC 1035). Names therefore mean
 * the same as on the host, with its hosts file and VPN. Other queries get an empty answer.
 */
final class NameServer {
  static final int PORT = 53;

  private static final int HEADER_SIZE = 12;
  private static final int LARGEST_LABEL = 63;
  private static final int TYPE_ADDRESS = 1;
  private static final int CLASS_INTERNET = 1;
  private static final int LARGEST_RESPONSE = 512; // Every client accepts this much.
  private static final int ANSWER_SIZE = 16;
  private static final int SECONDS_TO_LIVE = 30;
  private static final int IS_RESPONSE = 0x8000;
  private static final int OPERATION_MASK = 0x7800;
  private static final int RECURSION_DESIRED = 0x0100;
  private static final int RECURSION_AVAILABLE = 0x0080;
  private static final int NO_SUCH_NAME = 3;
  private static final int POINTER_TO_QUESTION = 0xC000 | HEADER_SIZE;
  private static final Pattern HOST_NAME = Pattern.compile("[A-Za-z0-9._-]+");

  /** Finds the addresses of a name, which may take long. */
  interface Resolver {
    InetAddress[] resolve(String name) throws UnknownHostException;
  }

  private record Question(String name, int type, int category, ByteBuffer encoded) {}

  private final Resolver resolver;

  NameServer(final Resolver resolver) {
    this.resolver = resolver;
  }

  /** Empty for anything but a query with one question. */
  Optional<ByteBuffer> answer(final ByteBuffer query) {
    if (query.remaining() < HEADER_SIZE
        || (query.getShort(2) & (IS_RESPONSE | OPERATION_MASK)) != 0
        || query.getShort(4) != 1) {
      return Optional.empty();
    }
    return question(query).map(question -> answer(query, question));
  }

  private static Optional<Question> question(final ByteBuffer query) {
    final StringBuilder name = new StringBuilder();
    int at = HEADER_SIZE;
    while (at < query.remaining() && query.get(at) != 0) {
      final int length = Byte.toUnsignedInt(query.get(at));
      if (length > LARGEST_LABEL || at + 1 + length >= query.remaining()) {
        return Optional.empty();
      }
      final byte[] label = new byte[length];
      query.get(at + 1, label);
      name.append(name.isEmpty() ? "" : ".").append(new String(label, StandardCharsets.ISO_8859_1));
      at += 1 + length;
    }
    if (at + 5 > query.remaining()) {
      return Optional.empty();
    }
    return Optional.of(
        new Question(
            name.toString(),
            query.getShort(at + 1),
            query.getShort(at + 3),
            query.slice(HEADER_SIZE, at + 5 - HEADER_SIZE)));
  }

  private ByteBuffer answer(final ByteBuffer query, final Question question) {
    if (question.type() != TYPE_ADDRESS || question.category() != CLASS_INTERNET) {
      return response(query, question, 0, List.of());
    }
    try {
      return response(query, question, 0, resolve(question.name()));
    } catch (final UnknownHostException e) {
      return response(query, question, NO_SUCH_NAME, List.of());
    }
  }

  private List<InetAddress> resolve(final String name) throws UnknownHostException {
    if (!HOST_NAME.matcher(name).matches()) {
      throw new UnknownHostException(name);
    }
    return Stream.of(resolver.resolve(name)).filter(Inet4Address.class::isInstance).toList();
  }

  private static ByteBuffer response(
      final ByteBuffer query,
      final Question question,
      final int error,
      final List<InetAddress> found) {
    final int room = LARGEST_RESPONSE - HEADER_SIZE - question.encoded().remaining();
    final List<InetAddress> addresses =
        found.subList(0, Math.clamp(room / ANSWER_SIZE, 0, found.size()));
    final int flags = IS_RESPONSE | RECURSION_AVAILABLE | error;
    final ByteBuffer response =
        ByteBuffer.allocate(
                HEADER_SIZE + question.encoded().remaining() + ANSWER_SIZE * addresses.size())
            .putShort(query.getShort(0))
            .putShort((short) (flags | query.getShort(2) & RECURSION_DESIRED))
            .putShort((short) 1)
            .putShort((short) addresses.size())
            .putInt(0)
            .put(question.encoded().duplicate());
    for (final InetAddress address : addresses) {
      response
          .putShort((short) POINTER_TO_QUESTION)
          .putShort((short) TYPE_ADDRESS)
          .putShort((short) CLASS_INTERNET)
          .putInt(SECONDS_TO_LIVE)
          .putShort((short) 4)
          .put(address.getAddress());
    }
    return response.flip();
  }
}
