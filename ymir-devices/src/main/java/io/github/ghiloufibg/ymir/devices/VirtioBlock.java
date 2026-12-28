package io.github.ghiloufibg.ymir.devices;

import io.github.ghiloufibg.ymir.core.Device;
import io.github.ghiloufibg.ymir.core.InterruptLine;
import io.github.ghiloufibg.ymir.core.PhysicalMemory;
import io.github.ghiloufibg.ymir.core.StateTransfer;
import io.github.ghiloufibg.ymir.core.YmirDeviceException;
import io.github.ghiloufibg.ymir.core.YmirLog;
import java.nio.ByteBuffer;
import java.util.List;

/**
 * A virtio block device behind the memory-mapped transport (virtio specification 1.2, sections 4.2
 * and 5.2). Requests complete synchronously, while the guest is notifying the queue.
 */
public final class VirtioBlock implements Device {
  private static final System.Logger LOG = YmirLog.of(VirtioBlock.class);

  private static final int MAGIC = 0x7472_6976; // "virt"
  private static final int VERSION = 2;
  private static final int BLOCK_DEVICE = 2;
  private static final int VENDOR = 0x5249_4D59; // "YMIR"
  private static final long FEATURE_FLUSH = 1L << 9;
  private static final long FEATURE_VERSION_1 = 1L << 32;
  private static final long FEATURES = FEATURE_FLUSH | FEATURE_VERSION_1;

  private static final int STATUS_FEATURES_OK = 8;
  private static final int STATUS_NEEDS_RESET = 64;
  private static final int USED_BUFFER_INTERRUPT = 1;
  private static final int CONFIGURATION_INTERRUPT = 2;

  private static final int REQUEST_READ = 0;
  private static final int REQUEST_WRITE = 1;
  private static final int REQUEST_FLUSH = 4;
  private static final int REQUEST_IDENTIFY = 8;
  private static final int HEADER_SIZE = 16;
  private static final int SECTOR = 512;
  private static final int RESULT_OK = 0;
  private static final int RESULT_ERROR = 1;
  private static final int RESULT_UNSUPPORTED = 2;
  private static final byte[] IDENTITY = new byte[20];

  static {
    IDENTITY[0] = 'y';
    IDENTITY[1] = 'm';
    IDENTITY[2] = 'i';
    IDENTITY[3] = 'r';
  }

  private final BlockStorage storage;
  private final PhysicalMemory memory;
  private final InterruptLine interrupt;
  private VirtQueue queue;
  private int deviceFeatureWord;
  private int driverFeatureWord;
  private long driverFeatures;
  private int queueSelector;
  private int status;
  private int interruptStatus;

  public VirtioBlock(
      final BlockStorage storage, final PhysicalMemory memory, final InterruptLine interrupt) {
    this.storage = storage;
    this.memory = memory;
    this.interrupt = interrupt;
    this.queue = new VirtQueue(memory);
  }

  /** Saves or restores the registers. The content of the disk is separate. */
  public void transfer(final StateTransfer state) {
    deviceFeatureWord = state.value(deviceFeatureWord);
    driverFeatureWord = state.value(driverFeatureWord);
    driverFeatures = state.value(driverFeatures);
    queueSelector = state.value(queueSelector);
    status = state.value(status);
    interruptStatus = state.value(interruptStatus);
    queue.transfer(state);
  }

  @Override
  public long read(final long offset, final int size) {
    if (offset >= 0x100) {
      // The configuration starts with the capacity in sectors. All other fields are zero.
      return offset < 0x108 ? RegisterAccess.extract(storage.size() / SECTOR, offset, size) : 0;
    }
    final int value =
        switch ((int) offset) {
          case 0x000 -> MAGIC;
          case 0x004 -> VERSION;
          case 0x008 -> BLOCK_DEVICE;
          case 0x00C -> VENDOR;
          case 0x010 -> deviceFeatureWord > 1 ? 0 : (int) (FEATURES >>> 32 * deviceFeatureWord);
          case 0x034 -> queueSelector == 0 ? VirtQueue.MAX_SIZE : 0;
          case 0x044 -> queueSelector == 0 && queue.isReady() ? 1 : 0;
          case 0x060 -> interruptStatus;
          case 0x070 -> status;
          default -> 0;
        };
    return Integer.toUnsignedLong(value);
  }

  @Override
  public void write(final long offset, final int size, final long value) {
    final int word = (int) value;
    switch ((int) offset) {
      case 0x014 -> deviceFeatureWord = word & 0x7FFF_FFFF;
      case 0x020 -> writeDriverFeatures(value & 0xFFFF_FFFFL);
      case 0x024 -> driverFeatureWord = word;
      case 0x030 -> queueSelector = word;
      case 0x050 -> notifyQueue(word);
      case 0x064 -> {
        interruptStatus &= ~word;
        interrupt.set(interruptStatus != 0);
      }
      case 0x070 -> writeStatus(word);
      default -> {
        if (queueSelector == 0) {
          queue.configure((int) offset, word);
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
        (driverFeatures & ~FEATURES) == 0 && (driverFeatures & FEATURE_VERSION_1) != 0;
    status = acceptable ? value : value & ~STATUS_FEATURES_OK;
  }

  private void reset() {
    queue = new VirtQueue(memory);
    status = 0;
    driverFeatures = 0;
    queueSelector = 0;
    interruptStatus = 0;
    interrupt.set(false);
  }

  private void notifyQueue(final int number) {
    if (number != 0 || !queue.isReady() || (status & STATUS_NEEDS_RESET) != 0) {
      return;
    }
    boolean completed = false;
    while (queue.hasNext()) {
      final VirtQueue.Chain chain = queue.next();
      if (chain == null || !process(chain)) {
        breakDevice();
        return;
      }
      completed = true;
    }
    if (completed) {
      signal(USED_BUFFER_INTERRUPT);
    }
  }

  /** The driver broke the protocol, so the device stops until it is reset (section 2.1.2). */
  private void breakDevice() {
    LOG.log(System.Logger.Level.WARNING, "Malformed virtio request, device stopped");
    status |= STATUS_NEEDS_RESET;
    signal(CONFIGURATION_INTERRUPT);
  }

  private void signal(final int cause) {
    interruptStatus |= cause;
    interrupt.set(true);
  }

  /**
   * A request is a readable 16-byte header, then data, then one writable status byte (section
   * 5.2.6). Returns false if it is malformed.
   */
  private boolean process(final VirtQueue.Chain chain) {
    final List<VirtQueue.Buffer> buffers = chain.buffers();
    final VirtQueue.Buffer header = buffers.getFirst();
    final VirtQueue.Buffer result = buffers.getLast();
    if (buffers.size() < 2
        || header.writable()
        || header.length() != HEADER_SIZE
        || !result.writable()
        || result.length() < 1) {
      return false;
    }
    final int type = (int) memory.read(header.address(), 4);
    final long sector = memory.read(header.address() + 8, 8);
    final List<VirtQueue.Buffer> data = buffers.subList(1, buffers.size() - 1);
    final boolean deviceWrites = type == REQUEST_READ || type == REQUEST_IDENTIFY;
    if (type != REQUEST_FLUSH && data.stream().anyMatch(b -> b.writable() != deviceWrites)) {
      return false;
    }
    final int outcome = execute(type, sector, data);
    memory.write(result.address(), 1, outcome);
    final long written =
        deviceWrites && outcome == RESULT_OK
            ? data.stream().mapToLong(VirtQueue.Buffer::length).sum()
            : 0;
    queue.complete(chain, written + 1);
    return true;
  }

  private int execute(final int type, final long sector, final List<VirtQueue.Buffer> data) {
    try {
      return switch (type) {
        case REQUEST_READ, REQUEST_WRITE -> transfer(type == REQUEST_WRITE, sector, data);
        case REQUEST_FLUSH -> {
          storage.flush();
          yield RESULT_OK;
        }
        case REQUEST_IDENTIFY -> identify(data);
        default -> RESULT_UNSUPPORTED;
      };
    } catch (final YmirDeviceException e) {
      LOG.log(System.Logger.Level.WARNING, "Disk request failed", e);
      return RESULT_ERROR;
    }
  }

  private int transfer(final boolean toDisk, final long sector, final List<VirtQueue.Buffer> data) {
    final long length = data.stream().mapToLong(VirtQueue.Buffer::length).sum();
    final long sectors = storage.size() / SECTOR;
    if (length % SECTOR != 0 || sector < 0 || sector > sectors - length / SECTOR) {
      return RESULT_ERROR;
    }
    long position = sector * SECTOR;
    for (final VirtQueue.Buffer buffer : data) {
      final ByteBuffer block = ByteBuffer.allocate(buffer.length());
      if (toDisk) {
        memory.readBytes(buffer.address(), block);
        storage.write(position, block.flip());
      } else {
        storage.read(position, block);
        memory.writeBytes(buffer.address(), block.flip());
      }
      position += buffer.length();
    }
    return RESULT_OK;
  }

  private int identify(final List<VirtQueue.Buffer> data) {
    if (data.size() != 1 || data.getFirst().length() < IDENTITY.length) {
      return RESULT_ERROR;
    }
    memory.writeBytes(data.getFirst().address(), ByteBuffer.wrap(IDENTITY));
    return RESULT_OK;
  }
}
