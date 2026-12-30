package io.github.ghiloufibg.ymir.machine;

import io.github.ghiloufibg.ymir.core.YmirImageException;
import io.github.ghiloufibg.ymir.cpu.Engine;
import io.github.ghiloufibg.ymir.devices.BlockStorage;
import io.github.ghiloufibg.ymir.devices.FileBlockStorage;
import io.github.ghiloufibg.ymir.devices.NetworkLink;
import io.github.ghiloufibg.ymir.memory.Ram;
import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.function.IntConsumer;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipException;

/**
 * Creates a machine from a file of {@link SnapshotWriter}. If the snapshot has a disk, {@link
 * #openDisk} must come first, then {@link #restore}.
 */
public final class SnapshotReader implements AutoCloseable {
  private final Path path;
  private final DataInputStream input;
  private final long ramSize;
  private final int harts;
  private final ClockMode clockMode;
  private final boolean hasNetwork;
  private final long diskSize;
  private boolean diskPending;

  /** What a snapshot does with each block that it holds, or that was full of zeros. */
  private interface BlockTarget {
    void accept(long position, byte[] block);
  }

  private interface Reading<T> {
    T run() throws IOException;
  }

  private SnapshotReader(final Path path, final DataInputStream input) throws IOException {
    this.path = path;
    this.input = input;
    this.ramSize = input.readLong();
    this.harts = input.readInt();
    this.clockMode = input.readBoolean() ? ClockMode.DETERMINISTIC : ClockMode.REAL_TIME;
    this.hasNetwork = input.readBoolean();
    this.diskSize = input.readLong();
    this.diskPending = diskSize >= 0;
  }

  public static SnapshotReader open(final Path path) {
    if (!Files.isRegularFile(path)) {
      throw new YmirImageException("Snapshot not found: " + path);
    }
    return reading(
        path,
        () -> {
          final DataInputStream file =
              new DataInputStream(new BufferedInputStream(Files.newInputStream(path)));
          try {
            checkHeader(path, file);
            return new SnapshotReader(
                path, new DataInputStream(new GZIPInputStream(file, 1 << 16)));
          } catch (final IOException | RuntimeException e) {
            file.close();
            throw e;
          }
        });
  }

  private static void checkHeader(final Path path, final DataInputStream file) throws IOException {
    if (file.readLong() != SnapshotWriter.MAGIC) {
      throw new YmirImageException("Not a snapshot: " + path);
    }
    final int version = file.readInt();
    if (version != SnapshotWriter.VERSION) {
      throw new YmirImageException(
          "Snapshot %s has format %d, but this version of Ymir reads only format %d"
              .formatted(path, version, SnapshotWriter.VERSION));
    }
  }

  private static <T> T reading(final Path path, final Reading<T> action) {
    try {
      return action.run();
    } catch (final EOFException | ZipException e) {
      throw damaged(path, e);
    } catch (final UncheckedIOException e) {
      final boolean damage =
          e.getCause() instanceof EOFException || e.getCause() instanceof ZipException;
      throw damage ? damaged(path, e) : new YmirImageException("Cannot read " + path, e);
    } catch (final IOException e) {
      throw new YmirImageException("Cannot read " + path, e);
    }
  }

  private static YmirImageException damaged(final Path path, final Exception cause) {
    return new YmirImageException("Snapshot is damaged or incomplete: " + path, cause);
  }

  /** The size of the disk, if there is one. */
  public OptionalLong diskSize() {
    return diskSize >= 0 ? OptionalLong.of(diskSize) : OptionalLong.empty();
  }

  public boolean hasNetwork() {
    return hasNetwork;
  }

  /** The machine that was saved, to run on this engine. */
  public MachineConfiguration configuration(final Engine engine) {
    return new MachineConfiguration(ramSize, harts, clockMode, true, engine);
  }

  /**
   * Opens a disk image for the restored machine. If the file does not exist, creates it from the
   * snapshot. If it does, it must have the content that the disk had, and it is never changed here.
   */
  public BlockStorage openDisk(final Path image) {
    if (!diskPending) {
      throw new IllegalStateException("There is no disk to read from the snapshot now");
    }
    diskPending = false;
    return Files.exists(image) ? openExisting(image) : create(image);
  }

  private BlockStorage openExisting(final Path image) {
    final BlockStorage storage = FileBlockStorage.open(image);
    try {
      final boolean[] same = {storage.size() == diskSize};
      readBlocks(
          diskSize,
          true,
          (position, block) -> {
            if (same[0]) {
              final byte[] existing = new byte[block.length];
              storage.read(position, ByteBuffer.wrap(existing));
              same[0] = Arrays.equals(existing, block);
            }
          });
      if (!same[0]) {
        throw new YmirImageException(
            ("Disk image %s has changed since the snapshot. Give the name of a file that does not"
                    + " exist, to create it from the snapshot")
                .formatted(image));
      }
      return storage;
    } catch (final RuntimeException e) {
      storage.close();
      throw e;
    }
  }

  private BlockStorage create(final Path image) {
    try {
      Files.createFile(image);
    } catch (final IOException e) {
      throw new YmirImageException("Cannot create disk image " + image, e);
    }
    try {
      try (RandomAccessFile file = new RandomAccessFile(image.toFile(), "rw")) {
        file.setLength(diskSize);
      } catch (final IOException e) {
        throw new YmirImageException("Cannot create disk image " + image, e);
      }
      final BlockStorage storage = FileBlockStorage.open(image);
      try {
        readBlocks(
            diskSize, false, (position, block) -> storage.write(position, ByteBuffer.wrap(block)));
        return storage;
      } catch (final RuntimeException e) {
        storage.close();
        throw e;
      }
    } catch (final RuntimeException e) {
      image.toFile().delete(); // Incomplete.
      throw e;
    }
  }

  /**
   * Creates the machine, which goes on with the instruction after the last one executed.
   *
   * @param disk what {@link #openDisk} returned
   * @param network closed together with the machine. Connections of the saved one are lost
   */
  public Machine restore(
      final Engine engine,
      final IntConsumer console,
      final Optional<BlockStorage> disk,
      final Optional<NetworkLink> network) {
    if (diskPending || disk.isPresent() != diskSize >= 0 || network.isPresent() != hasNetwork) {
      throw new IllegalStateException("The disk or network does not match the snapshot");
    }
    final Machine machine = new Machine(configuration(engine), console, disk, network);
    try {
      final Ram ram = machine.ram();
      reading(
          path,
          () -> {
            machine.transfer(new StateReader(input));
            readBlocks(
                ramSize,
                false,
                (position, block) -> ram.writeBytes(ram.base() + position, ByteBuffer.wrap(block)));
            // Reading to the end makes the decompressor check the checksum.
            if (input.readLong() != SnapshotWriter.END || input.read() >= 0) {
              throw new ZipException("No end mark");
            }
            return machine;
          });
      return machine;
    } catch (final RuntimeException e) {
      machine.close();
      throw e;
    }
  }

  /** For a machine without a network card. */
  public Machine restore(
      final Engine engine, final IntConsumer console, final Optional<BlockStorage> disk) {
    return restore(engine, console, disk, Optional.empty());
  }

  private void readBlocks(final long size, final boolean withZeros, final BlockTarget target) {
    reading(
        path,
        () -> {
          long next = 0;
          long position = input.readLong();
          while (position >= 0) {
            if (position % SnapshotWriter.BLOCK_SIZE != 0 || position < next || position >= size) {
              throw new ZipException("Invalid block position");
            }
            if (withZeros) {
              passZeros(next, position, size, target);
            }
            final byte[] block = new byte[blockLength(position, size)];
            input.readFully(block);
            target.accept(position, block);
            next = position + SnapshotWriter.BLOCK_SIZE;
            position = input.readLong();
          }
          if (withZeros) {
            passZeros(next, size, size, target);
          }
          return null;
        });
  }

  private static void passZeros(
      final long start, final long end, final long size, final BlockTarget target) {
    for (long at = start; at < end; at += SnapshotWriter.BLOCK_SIZE) {
      target.accept(at, new byte[blockLength(at, size)]);
    }
  }

  private static int blockLength(final long position, final long size) {
    return (int) Math.min(SnapshotWriter.BLOCK_SIZE, size - position);
  }

  @Override
  public void close() {
    try {
      input.close();
    } catch (final IOException e) {
      throw new YmirImageException("Cannot close " + path, e);
    }
  }
}
