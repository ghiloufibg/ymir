package io.github.ghiloufibg.ymir.tests;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.ghiloufibg.ymir.core.MemoryMap;
import io.github.ghiloufibg.ymir.core.YmirImageException;
import io.github.ghiloufibg.ymir.cpu.Engine;
import io.github.ghiloufibg.ymir.devices.BlockStorage;
import io.github.ghiloufibg.ymir.devices.FileBlockStorage;
import io.github.ghiloufibg.ymir.machine.ClockMode;
import io.github.ghiloufibg.ymir.machine.Machine;
import io.github.ghiloufibg.ymir.machine.MachineConfiguration;
import io.github.ghiloufibg.ymir.machine.SnapshotReader;
import io.github.ghiloufibg.ymir.machine.SnapshotWriter;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SnapshotTest {
  private static final MachineConfiguration SMALL =
      MachineConfiguration.deterministic().withRamSize(4L << 20);
  private static final int DISK_SIZE = 10 * 4096 + 512;

  @TempDir private Path directory;
  private Path snapshot;
  private Path disk;
  private byte[] diskContent;

  @BeforeEach
  void createDisk() throws IOException {
    snapshot = directory.resolve("machine.snapshot");
    disk = directory.resolve("disk");
    diskContent = new byte[DISK_SIZE];
    diskContent[5000] = 1;
    diskContent[DISK_SIZE - 1] = 2;
    Files.write(disk, diskContent);
  }

  private static Machine machine(
      final MachineConfiguration configuration, final BlockStorage storage) {
    return new Machine(configuration, value -> {}, Optional.ofNullable(storage));
  }

  private static Machine completeMachine(final BlockStorage storage) {
    return new Machine(
        SMALL.withHarts(3), value -> {}, Optional.of(storage), Optional.of(new UnpluggedCable()));
  }

  private void saveWithDisk() {
    try (BlockStorage storage = FileBlockStorage.open(disk);
        Machine machine = machine(SMALL, storage)) {
      SnapshotWriter.save(machine, snapshot);
    }
  }

  private void saveWithoutDisk() {
    try (Machine machine = machine(SMALL, null)) {
      machine.ram().write(0x8000_0000L, 8, 42);
      SnapshotWriter.save(machine, snapshot);
    }
  }

  private Machine restoreWithoutDisk() {
    try (SnapshotReader reader = SnapshotReader.open(snapshot)) {
      return reader.restore(Engine.COMPILER, value -> {}, Optional.empty());
    }
  }

  private void assertDamaged() {
    assertThatThrownBy(() -> restoreWithoutDisk().close())
        .isInstanceOf(YmirImageException.class)
        .hasMessageContaining("damaged");
  }

  @Test
  void every_field_is_restored() {
    final Map<String, Object> saved;
    try (BlockStorage storage = FileBlockStorage.open(disk);
        Machine machine = completeMachine(storage)) {
      MachineFields.scramble(machine, new Random(1));
      saved = MachineFields.read(machine);
      SnapshotWriter.save(machine, snapshot);
      assertThat(MachineFields.differences(MachineFields.read(machine), saved))
          .isEmpty(); // Saving changes nothing.
    }

    try (SnapshotReader reader = SnapshotReader.open(snapshot);
        BlockStorage storage = reader.openDisk(disk);
        Machine machine =
            reader.restore(
                Engine.REFERENCE,
                value -> {},
                Optional.of(storage),
                Optional.of(new UnpluggedCable()))) {
      assertThat(reader.hasNetwork()).isTrue();
      assertThat(MachineFields.differences(MachineFields.read(machine), saved)).isEmpty();
    }
    assertThat(saved)
        .containsKeys(
            "Hart.pc",
            "Hart.pc of object 3",
            "Turns.end",
            "Clint.timeCompare",
            "Plic.claimed",
            "VirtQueue.nextUsed",
            "VirtQueue.nextUsed of object 3",
            "VirtioBlock.status",
            "VirtioNetwork.status",
            "Tlb.tags",
            "Deterministic.skippedCycles")
        .hasSizeGreaterThan(60);
  }

  @Test
  void memory_is_restored() {
    final Random random = new Random(2);
    final byte[] page = new byte[4096];
    random.nextBytes(page);
    try (Machine machine = machine(SMALL, null)) {
      machine.ram().writeBytes(0x8010_0800L, ByteBuffer.wrap(page));
      SnapshotWriter.save(machine, snapshot);
      try (Machine restored = restoreWithoutDisk()) {
        assertThat(restored.ram().segment().mismatch(machine.ram().segment())).isEqualTo(-1);
      }
    }
  }

  @Test
  void real_time_goes_on_from_the_saved_time() {
    final MachineConfiguration realTime = SMALL.withClockMode(ClockMode.REAL_TIME);
    try (Machine machine = machine(realTime, null)) {
      machine.bus().write(0x0200_BFF8L, 8, 1L << 40);
      SnapshotWriter.save(machine, snapshot);
    }
    try (Machine restored = restoreWithoutDisk()) {
      final long minute = 600_000_000L;
      assertThat(restored.bus().read(0x0200_BFF8L, 8)).isBetween(1L << 40, (1L << 40) + minute);
    }
  }

  @Test
  void a_network_card_must_match_the_snapshot() {
    saveWithoutDisk();

    try (SnapshotReader reader = SnapshotReader.open(snapshot);
        UnpluggedCable cable = new UnpluggedCable()) {
      assertThat(reader.hasNetwork()).isFalse();
      assertThatThrownBy(
              () ->
                  reader.restore(
                      Engine.COMPILER, value -> {}, Optional.empty(), Optional.of(cable)))
          .isInstanceOf(IllegalStateException.class);
    }
  }

  @Test
  void a_missing_disk_image_is_created() throws IOException {
    saveWithDisk();
    final Path copy = directory.resolve("copy");

    try (SnapshotReader reader = SnapshotReader.open(snapshot);
        BlockStorage storage = reader.openDisk(copy);
        Machine machine = reader.restore(Engine.COMPILER, value -> {}, Optional.of(storage))) {
      assertThat(reader.diskSize()).hasValue(DISK_SIZE);
      assertThat(machine.hart().pc()).isEqualTo(0x8000_0000L);
    }
    assertThat(copy).hasBinaryContent(diskContent);
  }

  @ParameterizedTest
  @ValueSource(ints = {0, 5000, DISK_SIZE - 1})
  void aChangedDiskImageIsRefusedAndKept(final int position) throws IOException {
    saveWithDisk();
    diskContent[position] = 9;
    Files.write(disk, diskContent);

    assertDiskRefused();
  }

  @Test
  void a_disk_image_of_another_size_is_refused_and_kept() throws IOException {
    saveWithDisk();
    diskContent = new byte[512];
    Files.write(disk, diskContent);

    assertDiskRefused();
  }

  private void assertDiskRefused() {
    try (SnapshotReader reader = SnapshotReader.open(snapshot)) {
      assertThatThrownBy(() -> reader.openDisk(disk))
          .isInstanceOf(YmirImageException.class)
          .hasMessageContaining("has changed since the snapshot");
    }
    assertThat(disk).hasBinaryContent(diskContent);
  }

  @Test
  void a_damaged_snapshot_is_refused() throws IOException {
    saveWithoutDisk();
    final byte[] content = Files.readAllBytes(snapshot);

    Files.write(snapshot, Arrays.copyOf(content, content.length - 1));
    assertDamaged();
    Files.write(snapshot, Arrays.copyOf(content, 200));
    assertDamaged();
    content[content.length - 6] ^= 1; // The checksum.
    Files.write(snapshot, content);
    assertDamaged();
  }

  @Test
  void a_damaged_snapshot_leaves_no_disk_image_behind() throws IOException {
    new Random(3).nextBytes(diskContent); // Does not compress, so that half the file is disk.
    Files.write(disk, diskContent);
    saveWithDisk();
    Files.write(snapshot, Arrays.copyOf(Files.readAllBytes(snapshot), 20_000));
    final Path copy = directory.resolve("copy");

    try (SnapshotReader reader = SnapshotReader.open(snapshot)) {
      assertThatThrownBy(() -> reader.openDisk(copy)).isInstanceOf(YmirImageException.class);
    }
    assertThat(copy).doesNotExist();
  }

  @Test
  void other_files_and_formats_are_refused() throws IOException {
    assertThatThrownBy(() -> SnapshotReader.open(directory.resolve("none")))
        .hasMessageContaining("Snapshot not found");
    assertThatThrownBy(() -> SnapshotReader.open(disk)).hasMessageContaining("Not a snapshot");

    saveWithoutDisk();
    final byte[] content = Files.readAllBytes(snapshot);
    content[11] = 99;
    Files.write(snapshot, content);
    assertThatThrownBy(() -> SnapshotReader.open(snapshot)).hasMessageContaining("has format 99");
  }

  @Test
  void a_stopped_machine_is_not_saved() {
    try (Machine machine = machine(SMALL, null)) {
      machine.bus().write(MemoryMap.FINISHER_BASE, 4, 0x5555);

      assertThatThrownBy(() -> SnapshotWriter.save(machine, snapshot))
          .isInstanceOf(YmirImageException.class)
          .hasMessageContaining("has stopped");
    }
    assertThat(snapshot).doesNotExist();
  }

  @Test
  void a_failed_save_leaves_nothing_behind() throws IOException {
    final Path occupied = Files.createDirectories(directory.resolve("occupied/file")).getParent();
    try (Machine machine = machine(SMALL, null)) {
      assertThatThrownBy(() -> SnapshotWriter.save(machine, occupied))
          .isInstanceOf(YmirImageException.class);
      assertThatThrownBy(() -> SnapshotWriter.save(machine, directory.resolve("none/file")))
          .isInstanceOf(YmirImageException.class);
    }
    try (var files = Files.list(directory)) {
      assertThat(files).containsExactlyInAnyOrder(disk, occupied);
    }
  }
}
