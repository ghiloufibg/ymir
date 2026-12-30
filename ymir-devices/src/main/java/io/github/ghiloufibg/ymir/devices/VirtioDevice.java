package io.github.ghiloufibg.ymir.devices;

import io.github.ghiloufibg.ymir.core.Device;
import io.github.ghiloufibg.ymir.core.InterruptLine;
import io.github.ghiloufibg.ymir.core.PhysicalMemory;
import io.github.ghiloufibg.ymir.core.StateTransfer;
import io.github.ghiloufibg.ymir.core.YmirLog;
import java.util.List;
import java.util.stream.Stream;

/**
 * What all virtio devices have in common: the registers of the memory-mapped transport (virtio
 * specification 1.2, section 4.2) and the negotiation with the driver.
 */
abstract class VirtioDevice implements Device {
  private static final System.Logger LOG = YmirLog.of(VirtioDevice.class);

  private static final int MAGIC = 0x7472_6976; // "virt"
  private static final int VERSION = 2;
  private static final int VENDOR = 0x5249_4D59; // "YMIR"
  private static final int CONFIGURATION = 0x100;
  private static final long FEATURE_VERSION_1 = 1L << 32;

  private static final int STATUS_DRIVER_OK = 4;
  private static final int STATUS_FEATURES_OK = 8;
  private static final int STATUS_NEEDS_RESET = 64;
  private static final int USED_BUFFER_INTERRUPT = 1;
  private static final int CONFIGURATION_INTERRUPT = 2;

  private final int type;
  private final long features;
  private final List<VirtQueue> queues;
  private final InterruptLine interrupt;
  private int deviceFeatureWord;
  private int driverFeatureWord;
  private long driverFeatures;
  private int queueSelector;
  private int status;
  private int interruptStatus;

  /**
   * @param type the device number of the specification, section 5
   * @param features offered in addition to following version 1 of the specification
   */
  VirtioDevice(
      final int type,
      final long features,
      final int queueCount,
      final PhysicalMemory memory,
      final InterruptLine interrupt) {
    this.type = type;
    this.features = features | FEATURE_VERSION_1;
    this.queues = Stream.generate(() -> new VirtQueue(memory)).limit(queueCount).toList();
    this.interrupt = interrupt;
  }

  /** Reads the configuration space of the device. */
  abstract long readConfiguration(long offset, int size);

  /** The driver has added buffers to a queue, which is ready. */
  abstract void notified(int queue);

  /** Saves or restores the registers. */
  public final void transfer(final StateTransfer state) {
    deviceFeatureWord = state.value(deviceFeatureWord);
    driverFeatureWord = state.value(driverFeatureWord);
    driverFeatures = state.value(driverFeatures);
    queueSelector = state.value(queueSelector);
    status = state.value(status);
    interruptStatus = state.value(interruptStatus);
    queues.forEach(queue -> queue.transfer(state));
  }

  final VirtQueue queue(final int number) {
    return queues.get(number);
  }

  final boolean isUsable(final int queue) {
    return queue(queue).isReady() && (status & STATUS_NEEDS_RESET) == 0;
  }

  final boolean isStarted() {
    return (status & STATUS_DRIVER_OK) != 0;
  }

  private boolean isQueueSelected() {
    return queueSelector >= 0 && queueSelector < queues.size();
  }

  @Override
  public final long read(final long offset, final int size) {
    if (offset >= CONFIGURATION) {
      return readConfiguration(offset - CONFIGURATION, size);
    }
    final int value =
        switch ((int) offset) {
          case 0x000 -> MAGIC;
          case 0x004 -> VERSION;
          case 0x008 -> type;
          case 0x00C -> VENDOR;
          case 0x010 -> deviceFeatureWord > 1 ? 0 : (int) (features >>> 32 * deviceFeatureWord);
          case 0x034 -> isQueueSelected() ? VirtQueue.MAX_SIZE : 0;
          case 0x044 -> isQueueSelected() && queue(queueSelector).isReady() ? 1 : 0;
          case 0x060 -> interruptStatus;
          case 0x070 -> status;
          default -> 0;
        };
    return Integer.toUnsignedLong(value);
  }

  @Override
  public final void write(final long offset, final int size, final long value) {
    final int word = (int) value;
    switch ((int) offset) {
      case 0x014 -> deviceFeatureWord = word & 0x7FFF_FFFF;
      case 0x020 -> writeDriverFeatures(value & 0xFFFF_FFFFL);
      case 0x024 -> driverFeatureWord = word;
      case 0x030 -> queueSelector = word;
      case 0x050 -> {
        if (word >= 0 && word < queues.size() && isUsable(word)) {
          notified(word);
        }
      }
      case 0x064 -> {
        interruptStatus &= ~word;
        interrupt.set(interruptStatus != 0);
      }
      case 0x070 -> writeStatus(word);
      default -> {
        if (isQueueSelected()) {
          queue(queueSelector).configure((int) offset, word);
        }
      }
    }
  }

  private void writeDriverFeatures(final long value) {
    if (driverFeatureWord == 0) {
      driverFeatures = driverFeatures & ~0xFFFF_FFFFL | value;
    } else if (driverFeatureWord == 1) {
      driverFeatures = driverFeatures & 0xFFFF_FFFFL | value << 32;
    }
  }

  private void writeStatus(final int value) {
    if (value == 0) {
      reset();
      return;
    }
    // A driver that asks for features not offered finds FEATURES_OK cleared.
    final boolean acceptable =
        (driverFeatures & ~features) == 0 && (driverFeatures & FEATURE_VERSION_1) != 0;
    status = acceptable ? value : value & ~STATUS_FEATURES_OK;
  }

  private void reset() {
    queues.forEach(VirtQueue::reset);
    status = 0;
    driverFeatures = 0;
    queueSelector = 0;
    interruptStatus = 0;
    interrupt.set(false);
  }

  /** The driver broke the protocol, so the device stops until it is reset (section 2.1.2). */
  final void breakDevice() {
    LOG.log(System.Logger.Level.WARNING, "Malformed virtio request, device stopped");
    status |= STATUS_NEEDS_RESET;
    signal(CONFIGURATION_INTERRUPT);
  }

  final void signalUsedBuffers() {
    signal(USED_BUFFER_INTERRUPT);
  }

  private void signal(final int cause) {
    interruptStatus |= cause;
    interrupt.set(true);
  }
}
