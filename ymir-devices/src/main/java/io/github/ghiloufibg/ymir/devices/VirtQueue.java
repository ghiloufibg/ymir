package io.github.ghiloufibg.ymir.devices;

import io.github.ghiloufibg.ymir.core.PhysicalMemory;
import io.github.ghiloufibg.ymir.core.StateTransfer;
import java.util.ArrayList;
import java.util.List;

/**
 * A split virtqueue, seen from the device (virtio specification 1.2, section 2.7). The guest
 * controls every address in it, so all of them are checked.
 *
 * <pre>
 * descriptor: address (8 bytes), length (4), flags (2), next (2)
 * available:  flags (2), index (2), ring of descriptor numbers (2 each)
 * used:       flags (2), index (2), ring of descriptor number (4) and written length (4)
 * </pre>
 */
final class VirtQueue {
  static final int MAX_SIZE = 256;

  private static final int DESCRIPTOR_SIZE = 16;
  private static final int FLAG_NEXT = 1;
  private static final int FLAG_WRITABLE = 2;
  private static final int FLAG_INDIRECT = 4;

  /** One guest buffer, already checked to be in RAM. */
  record Buffer(long address, int length, boolean writable) {}

  /** The buffers of one request, identified by the number of its first descriptor. */
  record Chain(int head, List<Buffer> buffers) {
    long length() {
      return buffers.stream().mapToLong(Buffer::length).sum();
    }
  }

  private final PhysicalMemory memory;
  private int size;
  private boolean ready;
  private long descriptors;
  private long available;
  private long used;
  private int nextAvailable;
  private int nextUsed;

  VirtQueue(final PhysicalMemory memory) {
    this.memory = memory;
    reset();
  }

  void reset() {
    size = MAX_SIZE;
    ready = false;
    descriptors = 0;
    available = 0;
    used = 0;
    nextAvailable = 0;
    nextUsed = 0;
  }

  void transfer(final StateTransfer state) {
    size = state.value(size);
    ready = state.value(ready);
    descriptors = state.value(descriptors);
    available = state.value(available);
    used = state.value(used);
    nextAvailable = state.value(nextAvailable);
    nextUsed = state.value(nextUsed);
  }

  boolean isReady() {
    return ready;
  }

  /** Handles a write to one of the transport's queue registers. */
  void configure(final int register, final int value) {
    switch (register) {
      case 0x038 -> size = value;
      case 0x044 -> ready = value == 1 && isUsable();
      case 0x080 -> descriptors = withLow(descriptors, value);
      case 0x084 -> descriptors = withHigh(descriptors, value);
      case 0x090 -> available = withLow(available, value);
      case 0x094 -> available = withHigh(available, value);
      case 0x0A0 -> used = withLow(used, value);
      case 0x0A4 -> used = withHigh(used, value);
      default -> {
        // Not a queue register.
      }
    }
  }

  private boolean isUsable() {
    return size > 0
        && size <= MAX_SIZE
        && Integer.bitCount(size) == 1
        && memory.contains(descriptors, (long) size * DESCRIPTOR_SIZE)
        && memory.contains(available, 4 + 2L * size)
        && memory.contains(used, 4 + 8L * size);
  }

  private static long withLow(final long address, final int value) {
    return address & 0xFFFF_FFFF_0000_0000L | Integer.toUnsignedLong(value);
  }

  private static long withHigh(final long address, final int value) {
    return address & 0xFFFF_FFFFL | (long) value << 32;
  }

  boolean hasNext() {
    return (int) memory.read(available + 2, 2) != nextAvailable;
  }

  /** Returns the next request, or null if its descriptors are malformed. */
  Chain next() {
    final int head = (int) memory.read(available + 4 + 2L * (nextAvailable & size - 1), 2);
    nextAvailable = nextAvailable + 1 & 0xFFFF;
    final List<Buffer> buffers = new ArrayList<>();
    int index = head;
    while (index < size && buffers.size() < size) {
      final long descriptor = descriptors + (long) index * DESCRIPTOR_SIZE;
      final long address = memory.read(descriptor, 8);
      final int length = (int) memory.read(descriptor + 8, 4);
      final int flags = (int) memory.read(descriptor + 12, 2);
      if ((flags & FLAG_INDIRECT) != 0 || !memory.contains(address, length)) {
        return null;
      }
      buffers.add(new Buffer(address, length, (flags & FLAG_WRITABLE) != 0));
      if ((flags & FLAG_NEXT) == 0) {
        return new Chain(head, List.copyOf(buffers));
      }
      index = (int) memory.read(descriptor + 14, 2);
    }
    return null; // Out of range, or a loop.
  }

  void complete(final Chain chain, final long written) {
    final long element = used + 4 + 8L * (nextUsed & size - 1);
    memory.write(element, 4, chain.head());
    memory.write(element + 4, 4, written);
    nextUsed = nextUsed + 1 & 0xFFFF;
    memory.write(used + 2, 2, nextUsed);
  }
}
