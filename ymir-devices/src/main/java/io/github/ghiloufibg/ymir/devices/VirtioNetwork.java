package io.github.ghiloufibg.ymir.devices;

import io.github.ghiloufibg.ymir.core.InterruptLine;
import io.github.ghiloufibg.ymir.core.PhysicalMemory;
import java.nio.ByteBuffer;

/**
 * A virtio network card without any offloading (virtio specification 1.2, section 5.1). Every frame
 * follows a header, which then has nothing to say.
 */
public final class VirtioNetwork extends VirtioDevice {
  private static final int NETWORK_CARD = 1;
  private static final long FEATURE_MAC_ADDRESS = 1L << 5;
  private static final int RECEIVE = 0;
  private static final int TRANSMIT = 1;
  private static final int HEADER_SIZE = 12;
  private static final int BUFFER_COUNT_OFFSET = 10;
  private static final int LARGEST_REQUEST = HEADER_SIZE + NetworkLink.MAX_FRAME_SIZE;

  /** 52:54:00:12:34:56, the first byte in the lowest bits. */
  private static final long MAC_ADDRESS = 0x5634_1200_5452L;

  private final NetworkLink link;
  private final PhysicalMemory memory;

  public VirtioNetwork(
      final NetworkLink link, final PhysicalMemory memory, final InterruptLine interrupt) {
    super(NETWORK_CARD, FEATURE_MAC_ADDRESS, 2, memory, interrupt);
    this.link = link;
    this.memory = memory;
  }

  @Override
  long readConfiguration(final long offset, final int size) {
    return offset < 8 ? RegisterAccess.extract(MAC_ADDRESS, offset, size) : 0;
  }

  @Override
  void notified(final int number) {
    if (number == TRANSMIT) {
      transmit();
    } else {
      update();
    }
  }

  private void transmit() {
    final VirtQueue queue = queue(TRANSMIT);
    boolean completed = false;
    while (queue.hasNext()) {
      final VirtQueue.Chain chain = queue.next();
      if (chain == null
          || chain.length() < HEADER_SIZE
          || chain.buffers().stream().anyMatch(VirtQueue.Buffer::writable)) {
        breakDevice();
        return;
      }
      if (chain.length() <= LARGEST_REQUEST) {
        link.send(read(chain));
      }
      queue.complete(chain, 0);
      completed = true;
    }
    if (completed) {
      signalUsedBuffers();
    }
  }

  private byte[] read(final VirtQueue.Chain chain) {
    final ByteBuffer request = ByteBuffer.allocate((int) chain.length());
    chain
        .buffers()
        .forEach(
            buffer -> {
              final ByteBuffer part = request.slice(request.position(), buffer.length());
              memory.readBytes(buffer.address(), part);
              request.position(request.position() + buffer.length());
            });
    final byte[] frame = new byte[request.capacity() - HEADER_SIZE];
    request.get(HEADER_SIZE, frame);
    return frame;
  }

  /** Delivers waiting frames as far as the guest has room. The machine calls this between runs. */
  public void update() {
    final VirtQueue queue = queue(RECEIVE);
    if (!isStarted() || !isUsable(RECEIVE)) {
      return;
    }
    boolean delivered = false;
    while (queue.hasNext()) {
      final byte[] frame = link.receive();
      if (frame == null) {
        break;
      }
      final VirtQueue.Chain chain = queue.next();
      if (chain == null
          || chain.length() < HEADER_SIZE + frame.length
          || !chain.buffers().stream().allMatch(VirtQueue.Buffer::writable)) {
        breakDevice();
        return;
      }
      write(chain, frame);
      queue.complete(chain, HEADER_SIZE + frame.length);
      delivered = true;
    }
    if (delivered) {
      signalUsedBuffers();
    }
  }

  private void write(final VirtQueue.Chain chain, final byte[] frame) {
    final ByteBuffer message = ByteBuffer.allocate(HEADER_SIZE + frame.length);
    message.put(BUFFER_COUNT_OFFSET, (byte) 1);
    message.put(HEADER_SIZE, frame);
    for (final VirtQueue.Buffer buffer : chain.buffers()) {
      final int length = Math.min(buffer.length(), message.remaining());
      memory.writeBytes(buffer.address(), message.slice(message.position(), length));
      message.position(message.position() + length);
    }
  }
}
