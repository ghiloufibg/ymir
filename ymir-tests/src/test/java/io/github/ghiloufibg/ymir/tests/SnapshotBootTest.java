package io.github.ghiloufibg.ymir.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.ghiloufibg.ymir.cpu.Engine;
import io.github.ghiloufibg.ymir.devices.BlockStorage;
import io.github.ghiloufibg.ymir.devices.FileBlockStorage;
import io.github.ghiloufibg.ymir.machine.BootImages;
import io.github.ghiloufibg.ymir.machine.BootLoader;
import io.github.ghiloufibg.ymir.machine.Machine;
import io.github.ghiloufibg.ymir.machine.MachineConfiguration;
import io.github.ghiloufibg.ymir.machine.SnapshotReader;
import io.github.ghiloufibg.ymir.machine.SnapshotWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Saves Linux in the middle of its work, and compares the restored machine with the original. */
@Tag("boot")
class SnapshotBootTest {
  private static final MachineConfiguration MACHINE = MachineConfiguration.deterministic();
  private static final long COMPARED_CYCLES = 15_000_000;
  private static final long AT_THE_PROMPT = 40_000_000;

  @TempDir private Path directory;

  /** What can be observed of a machine that ran on. */
  private record Outcome(String trace, String output, Map<String, Object> fields) {}

  private static Machine bootLinux(final BlockStorage storage, final StringBuilder output) {
    final Machine machine =
        new Machine(MACHINE, value -> output.append((char) value), Optional.of(storage));
    BootLoader.load(
        machine,
        MACHINE,
        new BootImages(
            Fixtures.path("linux/fw_dynamic.bin"),
            Fixtures.path("linux/Image"),
            Optional.empty(),
            "console=ttyS0 root=/dev/vda rw init=/init"));
    return machine;
  }

  private static void type(final Machine machine, final String text) {
    for (final byte value : text.getBytes(StandardCharsets.UTF_8)) {
      machine.type(value);
    }
  }

  /** Writes to the disk, and sleeps, so that the timer and the disk matter. */
  private static void runOn(final Machine machine) {
    machine.run(COMPARED_CYCLES / 2);
    type(machine, "ps > /root/list; sync; sleep 1; md5sum /root/list\n");
    machine.run(COMPARED_CYCLES / 2);
  }

  private static Outcome traceOn(final Machine machine, final StringBuilder output) {
    final int before = output.length();
    final TraceFingerprint fingerprint = new TraceFingerprint(machine.hart());
    machine.hart().setListener(fingerprint);
    runOn(machine);
    return new Outcome(
        fingerprint.toString(), output.substring(before), MachineFields.read(machine));
  }

  /** In the firmware, in the early kernel, during the boot, and at the prompt. */
  @ParameterizedTest
  @ValueSource(longs = {1_234_567, 9_000_001, 25_000_003, AT_THE_PROMPT})
  void aRestoredMachineContinuesWithTheSameTrace(final long savedAt) throws IOException {
    final Path disk = Files.copy(Fixtures.path("linux/rootfs.ext4"), directory.resolve("disk"));
    final Path copy = directory.resolve("copy");
    final Path snapshot = directory.resolve("snapshot");
    final Outcome expected;
    final StringBuilder output = new StringBuilder();
    try (BlockStorage storage = FileBlockStorage.open(disk);
        Machine original = bootLinux(storage, output)) {
      original.run(savedAt);
      type(original, "ls /bi"); // Input that the guest has not read yet.
      SnapshotWriter.save(original, snapshot);
      expected = traceOn(original, output);

      final StringBuilder restoredOutput = new StringBuilder();
      try (SnapshotReader reader = SnapshotReader.open(snapshot);
          BlockStorage restoredStorage = reader.openDisk(copy);
          Machine restored =
              reader.restore(
                  Engine.COMPILER,
                  v -> restoredOutput.append((char) v),
                  Optional.of(restoredStorage))) {
        final Outcome actual = traceOn(restored, restoredOutput);
        assertThat(actual.trace()).isEqualTo(expected.trace());
        assertThat(actual.output()).isEqualTo(expected.output());
        assertSameFields(actual.fields(), expected.fields());
        assertThat(restored.ram().segment().mismatch(original.ram().segment())).isEqualTo(-1);
      }
    }
    assertThat(Files.mismatch(disk, copy)).isEqualTo(-1);
    if (savedAt == AT_THE_PROMPT) {
      assertThat(expected.output()).contains("/root/list\r\n");
      assertThat(Files.mismatch(disk, Fixtures.path("linux/rootfs.ext4"))).isNotEqualTo(-1);
    }
  }

  @ParameterizedTest
  @EnumSource(names = {"INTERPRETER", "COMPILER", "EAGER_COMPILER"})
  void aSnapshotCanMoveToAnotherEngine(final Engine engine) throws IOException {
    final Path disk = Files.copy(Fixtures.path("linux/rootfs.ext4"), directory.resolve("disk"));
    final Path snapshot = directory.resolve("snapshot");
    try (BlockStorage storage = FileBlockStorage.open(disk);
        Machine original = bootLinux(storage, new StringBuilder())) {
      original.run(AT_THE_PROMPT);
      SnapshotWriter.save(original, snapshot);
      try (SnapshotReader reader = SnapshotReader.open(snapshot);
          BlockStorage copy = reader.openDisk(directory.resolve("copy"));
          Machine restored = reader.restore(engine, value -> {}, Optional.of(copy))) {
        original.hart().setListener(new TraceFingerprint(original.hart())); // Reference engine.
        runOn(original);
        runOn(restored);

        assertSameFields(MachineFields.read(restored), MachineFields.read(original));
        assertThat(restored.ram().segment().mismatch(original.ram().segment())).isEqualTo(-1);
      }
    }
  }

  private static void assertSameFields(
      final Map<String, Object> actual, final Map<String, Object> expected) {
    assertThat(MachineFields.differences(actual, expected)).isEmpty();
  }
}
