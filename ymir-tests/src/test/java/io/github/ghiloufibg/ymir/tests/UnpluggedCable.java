package io.github.ghiloufibg.ymir.tests;

import io.github.ghiloufibg.ymir.devices.NetworkLink;

/** A network on which nothing ever happens. */
final class UnpluggedCable implements NetworkLink {
  @Override
  public void send(final byte[] frame) {}

  @Override
  public byte[] receive() {
    return null;
  }

  @Override
  public void onArrival(final Runnable action) {}

  @Override
  public void close() {}
}
