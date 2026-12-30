package io.github.ghiloufibg.ymir.devices;

import io.github.ghiloufibg.ymir.core.InterruptLine;
import io.github.ghiloufibg.ymir.core.PhysicalMemory;
import io.github.ghiloufibg.ymir.core.YmirDeviceException;
import io.github.ghiloufibg.ymir.core.YmirLog;
import java.nio.ByteBuffer;
import java.util.List;

/**
 * A virtio block device (virtio specification 1.2, section 5.2). Requests complete synchronously,
 * while the guest is notifying the queue.
 */
public final class VirtioBlock extends VirtioDevice {
  private static final System.Logger LOG = YmirLog.of(VirtioBlock.class);

  private static final int BLOCK_DEVICE = 2;
  private static final long FEATURE_FLUSH = 1L << 9;
  private static final int REQUESTS = 0;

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

  public VirtioBlock(
      final BlockStorage storage, final PhysicalMemory memory, final InterruptLine interrupt) {
    super(BLOCK_DEVICE, FEATURE_FLUSH, 1, memory, interrupt);
    this.storage = storage;
    this.memory = memory;
  }

  /** It starts with the capacity in sectors. All other fields are zero. */
  @Override
  long readConfiguration(final long offset, final int size) {
    return offset < 8 ? RegisterAccess.extract(storage.size() / SECTOR, offset, size) : 0;
  }

  @Override
  void notified(final int number) {
    final VirtQueue queue = queue(REQUESTS);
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
      signalUsedBuffers();
    }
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
    queue(REQUESTS).complete(chain, written + 1);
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
