package io.github.ghiloufibg.ymir.tests;

import io.github.ghiloufibg.ymir.devices.NetworkLink;
import java.util.Random;

/** Loses some of the frames, in both directions. */
final class LossyCable implements NetworkLink {
  private static final int ONE_IN = 50;

  private final NetworkLink link;
  private final Random random = new Random(6);
  private int lost;

  LossyCable(final NetworkLink link) {
    this.link = link;
  }

  int lost() {
    return lost;
  }

  private boolean loses() {
    final boolean loses = random.nextInt(ONE_IN) == 0;
    lost += loses ? 1 : 0;
    return loses;
  }

  @Override
  public void send(final byte[] frame) {
    if (!loses()) {
      link.send(frame);
    }
  }

  @Override
  public byte[] receive() {
    byte[] frame = link.receive();
    while (frame != null && loses()) {
      frame = link.receive();
    }
    return frame;
  }

  @Override
  public void onArrival(final Runnable action) {
    link.onArrival(action);
  }

  @Override
  public void close() {
    link.close();
  }
}
