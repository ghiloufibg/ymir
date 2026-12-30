package io.github.ghiloufibg.ymir.network;

import java.io.IOException;
import java.nio.channels.Channel;

final class Channels {
  private Channels() {}

  /** For a channel that is no longer needed, so that a failure changes nothing. */
  static void closeQuietly(final Channel channel) {
    try {
      channel.close();
    } catch (final IOException e) {
      // The channel counts as closed even then.
    }
  }
}
