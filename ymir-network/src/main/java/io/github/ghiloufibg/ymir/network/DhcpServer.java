package io.github.ghiloufibg.ymir.network;

import java.nio.ByteBuffer;
import java.util.Optional;

/** Gives the guest its only possible address (RFC 2131 and 2132). */
final class DhcpServer {
  static final int SERVER_PORT = 67;
  static final int CLIENT_PORT = 68;

  private static final int REQUEST = 1;
  private static final int REPLY = 2;
  private static final int HEADER_SIZE = 240;
  private static final int COOKIE_OFFSET = 236;
  private static final int COOKIE = 0x6382_5363;
  private static final int LEASE_SECONDS = 86_400;

  private static final int OPTION_PADDING = 0;
  private static final int OPTION_NETMASK = 1;
  private static final int OPTION_ROUTER = 3;
  private static final int OPTION_NAME_SERVER = 6;
  private static final int OPTION_REQUESTED_ADDRESS = 50;
  private static final int OPTION_LEASE = 51;
  private static final int OPTION_MESSAGE_TYPE = 53;
  private static final int OPTION_SERVER = 54;
  private static final int OPTION_END = 255;

  private static final int DISCOVER = 1;
  private static final int OFFER = 2;
  private static final int REQUEST_ADDRESS = 3;
  private static final int ACCEPT = 5;
  private static final int REFUSE = 6;

  private DhcpServer() {}

  static Optional<ByteBuffer> answer(final ByteBuffer request) {
    if (request.remaining() < HEADER_SIZE
        || request.get(0) != REQUEST
        || request.getInt(COOKIE_OFFSET) != COOKIE) {
      return Optional.empty();
    }
    return switch (messageType(request)) {
      case DISCOVER -> Optional.of(reply(request, OFFER));
      case REQUEST_ADDRESS -> answerRequest(request);
      default -> Optional.empty();
    };
  }

  /** Empty if the guest has chosen another server. */
  private static Optional<ByteBuffer> answerRequest(final ByteBuffer request) {
    if (option(request, OPTION_SERVER, Addresses.GATEWAY) != Addresses.GATEWAY) {
      return Optional.empty();
    }
    final int current = request.getInt(12) == 0 ? Addresses.GUEST : request.getInt(12);
    final int wanted = option(request, OPTION_REQUESTED_ADDRESS, current);
    return Optional.of(reply(request, wanted == Addresses.GUEST ? ACCEPT : REFUSE));
  }

  private static int messageType(final ByteBuffer request) {
    final ByteBuffer value = find(request, OPTION_MESSAGE_TYPE);
    return value.remaining() == 1 ? value.get(0) : 0;
  }

  private static int option(final ByteBuffer request, final int number, final int otherwise) {
    final ByteBuffer value = find(request, number);
    return value.remaining() == 4 ? value.getInt(0) : otherwise;
  }

  /** The value of an option, empty without it. */
  private static ByteBuffer find(final ByteBuffer request, final int number) {
    final ByteBuffer options = request.slice(HEADER_SIZE, request.remaining() - HEADER_SIZE);
    while (options.remaining() >= 2) {
      final int kind = Byte.toUnsignedInt(options.get());
      if (kind == OPTION_PADDING) {
        continue;
      }
      final int size = Byte.toUnsignedInt(options.get());
      if (kind == OPTION_END || size > options.remaining()) {
        break;
      }
      if (kind == number) {
        return options.slice(options.position(), size);
      }
      options.position(options.position() + size);
    }
    return ByteBuffer.allocate(0);
  }

  private static ByteBuffer reply(final ByteBuffer request, final int type) {
    final ByteBuffer reply = ByteBuffer.allocate(300); // Some clients ignore shorter ones.
    reply.put(0, request, 0, HEADER_SIZE);
    reply.put(0, (byte) REPLY);
    reply.putInt(16, type == REFUSE ? 0 : Addresses.GUEST);
    reply.position(HEADER_SIZE);
    reply.put((byte) OPTION_MESSAGE_TYPE).put((byte) 1).put((byte) type);
    put(reply, OPTION_SERVER, Addresses.GATEWAY);
    if (type != REFUSE) {
      put(reply, OPTION_LEASE, LEASE_SECONDS);
      put(reply, OPTION_NETMASK, Addresses.NETMASK);
      put(reply, OPTION_ROUTER, Addresses.GATEWAY);
      put(reply, OPTION_NAME_SERVER, Addresses.NAME_SERVER);
    }
    reply.put((byte) OPTION_END);
    return reply.clear();
  }

  private static void put(final ByteBuffer reply, final int number, final int value) {
    reply.put((byte) number).put((byte) 4).putInt(value);
  }
}
