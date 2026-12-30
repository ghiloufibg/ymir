package io.github.ghiloufibg.ymir.machine;

import io.github.ghiloufibg.ymir.core.YmirDeviceException;
import io.github.ghiloufibg.ymir.core.YmirImageException;
import io.github.ghiloufibg.ymir.devices.BlockStorage;
import io.github.ghiloufibg.ymir.memory.Ram;
import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.Optional;
import java.util.function.ObjLongConsumer;
import java.util.zip.Deflater;
import java.util.zip.GZIPOutputStream;

/**
 * Writes a machine to a file, disk included, so that the snapshot stays valid when the guest goes
 * on. {@link SnapshotReader} reads it.
 *
 * <pre>
 * magic number, format version
 * compressed, with a checksum:
 *   RAM size, number of harts, clock mode, whether there is a network card, disk size or -1
 *   disk blocks, if there is a disk
 *   state of the harts and the devices
 *   RAM blocks
 *   end mark
 * </pre>
 *
 * Blocks are 4 KiB, each after its position. Those full of zeros are left out, and -1 ends them.
 */
public final class SnapshotWriter {
  static final long MAGIC = 0x594D_4952_534E_4150L; // "YMIRSNAP"

  /** Changes whenever any component transfers its state differently. */
  static final int VERSION = 4;

  static final int BLOCK_SIZE = 4096;
  static final long END = 0x454E_44L; // "END"

  private static final byte[] ZEROS = new byte[BLOCK_SIZE];

  private SnapshotWriter() {}

  /**
   * Replaces the file only once the snapshot is complete. The machine must not be running, and can
   * go on afterwards.
   */
  public static void save(final Machine machine, final Path path) {
    if (machine.isStopped()) {
      throw new YmirImageException(
          "The guest has stopped the machine, so there is nothing to save");
    }
    final Path directory = path.toAbsolutePath().getParent();
    try {
      final Path partial = Files.createTempFile(directory, path.getFileName().toString(), ".part");
      try {
        try (OutputStream file = new BufferedOutputStream(Files.newOutputStream(partial))) {
          write(machine, file);
        }
        Files.move(partial, path, StandardCopyOption.REPLACE_EXISTING);
      } finally {
        Files.deleteIfExists(partial);
      }
    } catch (final IOException | UncheckedIOException e) {
      throw new YmirImageException("Cannot save the machine to " + path, e);
    } catch (final YmirDeviceException e) {
      throw new YmirImageException("Cannot save the machine: " + e.getMessage(), e);
    }
  }

  private static void write(final Machine machine, final OutputStream file) throws IOException {
    final DataOutputStream header = new DataOutputStream(file);
    header.writeLong(MAGIC);
    header.writeInt(VERSION);
    final DataOutputStream output = new DataOutputStream(new FastGzip(file));

    final Ram ram = machine.ram();
    final Optional<BlockStorage> disk = machine.disk();
    output.writeLong(ram.size());
    output.writeInt(machine.harts().size());
    output.writeBoolean(machine.clockMode() == ClockMode.DETERMINISTIC);
    output.writeBoolean(machine.hasNetwork());
    output.writeLong(disk.map(BlockStorage::size).orElse(-1L));
    if (disk.isPresent()) {
      final BlockStorage storage = disk.get();
      writeBlocks(output, storage.size(), (block, at) -> storage.read(at, ByteBuffer.wrap(block)));
    }
    machine.transfer(new StateWriter(output));
    writeBlocks(
        output, ram.size(), (block, at) -> ram.readBytes(ram.base() + at, ByteBuffer.wrap(block)));
    output.writeLong(END);
    output.close();
  }

  private static void writeBlocks(
      final DataOutputStream output, final long size, final ObjLongConsumer<byte[]> source)
      throws IOException {
    for (long position = 0; position < size; position += BLOCK_SIZE) {
      final byte[] block = new byte[(int) Math.min(BLOCK_SIZE, size - position)];
      source.accept(block, position);
      if (!Arrays.equals(block, 0, block.length, ZEROS, 0, block.length)) {
        output.writeLong(position);
        output.write(block);
      }
    }
    output.writeLong(-1);
  }

  /** Compresses about as well as the default, in a third of the time. */
  private static final class FastGzip extends GZIPOutputStream {
    private FastGzip(final OutputStream target) throws IOException {
      super(target, 1 << 16);
      def.setLevel(Deflater.BEST_SPEED);
    }
  }
}
