package io.github.ghiloufibg.ymir.devices;

/**
 * The cable of a virtual network card. It carries Ethernet frames without their checksum, and like
 * a real one it may lose some. Only {@link #receive} is polled, so nothing here may block.
 */
public interface NetworkLink extends AutoCloseable {
  /** An Ethernet header and 1500 bytes. */
  int MAX_FRAME_SIZE = 1514;

  /** Takes a frame from the guest. */
  void send(byte[] frame);

  /** Returns the next frame for the guest, or null if there is none. */
  byte[] receive();

  /** Runs the action, on any thread, whenever a frame for the guest has arrived. */
  void onArrival(Runnable action);

  @Override
  void close();
}
