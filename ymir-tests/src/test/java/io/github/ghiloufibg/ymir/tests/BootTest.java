package io.github.ghiloufibg.ymir.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.ghiloufibg.ymir.devices.FileBlockStorage;
import io.github.ghiloufibg.ymir.machine.BootImages;
import io.github.ghiloufibg.ymir.machine.ClockMode;
import io.github.ghiloufibg.ymir.machine.MachineConfiguration;
import io.github.ghiloufibg.ymir.machine.StopReason;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Boots real firmware and the real Linux kernel. */
@Tag("boot")
class BootTest {
  private static final MachineConfiguration MACHINE = MachineConfiguration.deterministic();
  private static final Path FIRMWARE = Fixtures.path("linux/fw_dynamic.bin");
  private static final Path KERNEL = Fixtures.path("linux/Image");

  @TempDir private Path directory;

  private static BootImages linuxOnDisk() {
    return new BootImages(
        FIRMWARE, KERNEL, Optional.empty(), "console=ttyS0 root=/dev/vda rw init=/init");
  }

  private Path freshDisk(final String name) throws IOException {
    return Files.copy(Fixtures.path("linux/rootfs.ext4"), directory.resolve(name));
  }

  @Test
  void firmware_starts_a_supervisor_program_and_powers_off() {
    final BootImages images =
        new BootImages(FIRMWARE, Fixtures.path("linux/sbi-hello.bin"), Optional.empty(), "");
    try (GuestSession guest = new GuestSession(MACHINE, Optional.empty(), images)) {
      assertThat(guest.runUntilStopped()).isEqualTo(StopReason.POWER_OFF);

      assertThat(guest.output())
          .containsPattern("Platform Name +: ymir")
          .containsPattern("Platform HART Count +: 1\r?\n")
          .containsPattern("Platform Timer Device +: aclint-mtimer @ 10000000Hz")
          .containsPattern("Platform Console Device +: uart8250")
          .containsPattern("Platform Shutdown Device +: syscon-poweroff")
          .containsPattern("Boot HART Base ISA +: rv64imafdc")
          .contains("Hello from supervisor mode");
    }
  }

  @Test
  void linux_boots_from_an_initial_ram_disk() {
    final BootImages images =
        new BootImages(
            FIRMWARE,
            KERNEL,
            Optional.of(Fixtures.path("linux/initramfs.cpio")),
            "console=ttyS0 earlycon=sbi");
    try (GuestSession guest = new GuestSession(MACHINE, Optional.empty(), images)) {
      guest.expect("Welcome to Ymir");
      guest.expect("# ");

      assertThat(guest.command("ls /")).contains("bin").contains("proc");
    }
  }

  @Test
  void linux_boots_from_disk_and_keeps_its_files() throws IOException {
    final Path disk = freshDisk("disk.ext4");
    try (FileBlockStorage storage = FileBlockStorage.open(disk);
        GuestSession guest = new GuestSession(MACHINE, Optional.of(storage), linuxOnDisk())) {
      guest.expect("Welcome to Ymir");
      guest.expect("# ");

      assertThat(guest.command("uname -a")).contains("Linux ymir 6.12.0").contains("riscv64");
      assertThat(guest.command("cat /proc/cpuinfo")).contains("rv64imafdc").contains("sv39");
      assertThat(guest.command("ls /")).contains("bin").contains("lost+found");
      guest.command("echo persistent > /root/note");
      guest.type("exit\n");

      assertThat(guest.runUntilStopped()).isEqualTo(StopReason.POWER_OFF);
    }
    try (FileBlockStorage storage = FileBlockStorage.open(disk);
        GuestSession guest = new GuestSession(MACHINE, Optional.of(storage), linuxOnDisk())) {
      guest.expect("# ");

      assertThat(guest.command("cat /root/note")).contains("persistent");
    }
  }

  @ParameterizedTest
  @CsvSource({"2, DETERMINISTIC", "4, DETERMINISTIC", "8, DETERMINISTIC", "4, REAL_TIME"})
  void linuxUsesEveryHart(final int harts, final ClockMode clockMode) throws IOException {
    final MachineConfiguration configuration = MACHINE.withHarts(harts).withClockMode(clockMode);
    try (FileBlockStorage storage = FileBlockStorage.open(freshDisk("disk"));
        GuestSession guest = new GuestSession(configuration, Optional.of(storage), linuxOnDisk())) {
      assertThat(guest.machine().harts())
          .allMatch(hart -> hart.register(10) == hart.id(), "a0 holds the hart's number");
      guest.expect("Platform HART Count         : " + harts);
      guest.expect("# ");

      final String processors = guest.command("cat /proc/cpuinfo");
      for (int id = 0; id < harts; id++) {
        assertThat(processors).containsPattern("processor\\s+: " + id + "\r?\n");
        assertThat(processors).containsPattern("hart\\s+: " + id + "\r?\n");
      }
      assertThat(guest.command("cat /sys/devices/system/cpu/online")).contains("0-" + (harts - 1));

      final List<Long> before = cyclesOf(guest);
      final String work = "for i in $(seq 2000); do :; done & ".repeat(harts);
      guest.command(work + "wait; echo done");
      for (int id = 0; id < harts; id++) {
        assertThat(cyclesOf(guest).get(id) - before.get(id))
            .as("hart %d", id)
            .isGreaterThan(1L << 22);
      }
      guest.type("exit\n");
      assertThat(guest.runUntilStopped()).isEqualTo(StopReason.POWER_OFF);
    }
  }

  private static List<Long> cyclesOf(final GuestSession guest) {
    return guest.machine().harts().stream().map(hart -> hart.control().cycles()).toList();
  }

  @ParameterizedTest
  @ValueSource(ints = {1, 4})
  void twoBootsExecuteTheSameInstructions(final int harts) throws IOException {
    assertThat(bootFingerprint("first", harts)).isEqualTo(bootFingerprint("second", harts));
  }

  private String bootFingerprint(final String name, final int harts) throws IOException {
    try (FileBlockStorage storage = FileBlockStorage.open(freshDisk(name));
        GuestSession guest =
            new GuestSession(MACHINE.withHarts(harts), Optional.of(storage), linuxOnDisk())) {
      final TraceFingerprint fingerprint = TraceFingerprint.of(guest.machine());
      guest.expect("# ");
      guest.command("ls -la /bin");
      return fingerprint.toString();
    }
  }

  @Test
  void a_corrupt_disk_makes_the_kernel_say_so() throws IOException {
    final Path disk = freshDisk("corrupt.ext4");
    Files.write(disk, new byte[1 << 20], StandardOpenOption.WRITE);
    try (FileBlockStorage storage = FileBlockStorage.open(disk);
        GuestSession guest = new GuestSession(MACHINE, Optional.of(storage), linuxOnDisk())) {
      guest.expect("Kernel panic - not syncing: VFS: Unable to mount root fs");
    }
  }

  @Test
  void device_tree_compiler_accepts_the_generated_tree() throws Exception {
    final BootImages images = new BootImages(FIRMWARE, KERNEL, Optional.empty(), "console=ttyS0");
    final Path blob = directory.resolve("tree.dtb");
    try (GuestSession guest = new GuestSession(MACHINE, Optional.empty(), images)) {
      Files.write(blob, treeOf(guest));
    }

    final Process dtc =
        new ProcessBuilder("dtc", "-I", "dtb", "-O", "dts", blob.toString())
            .redirectError(directory.resolve("errors").toFile())
            .start();
    final String source = new String(dtc.getInputStream().readAllBytes());

    assertThat(OptionalInt.of(dtc.waitFor())).hasValue(0);
    assertThat(source)
        .contains("serial@10000000")
        .contains("bootargs = \"console=ttyS0\"")
        .doesNotContain("virtio_mmio");
  }

  private static byte[] treeOf(final GuestSession guest) {
    final var ram = guest.machine().ram();
    final long address = guest.machine().hart().register(11);
    final int size = Integer.reverseBytes((int) ram.read(address + 4, 4));
    final var tree = java.nio.ByteBuffer.allocate(size);
    ram.readBytes(address, tree);
    return tree.array();
  }
}
