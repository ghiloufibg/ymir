package io.github.ghiloufibg.ymir.tests;

import io.github.ghiloufibg.ymir.cpu.Engine;
import io.github.ghiloufibg.ymir.devices.FileBlockStorage;
import io.github.ghiloufibg.ymir.machine.BootImages;
import io.github.ghiloufibg.ymir.machine.MachineConfiguration;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.Optional;

/** Measures the figures in the README. Started by scripts/benchmark.sh. */
final class Benchmark {
  private static final String WORK =
      "dd if=/dev/zero bs=1024 count=20000 2>/dev/null | md5sum;"
          + " i=0; while [ $i -lt 40000 ]; do i=$((i+1)); done; ls -lR /bin /sys > /dev/null";

  private Benchmark() {}

  /** Takes the number of runs, and an engine. The first includes the start of the JVM. */
  public static void main(final String[] arguments) throws IOException {
    final int runs = Integer.parseInt(arguments[0]);
    final Engine engine = Engine.valueOf(arguments[1]);
    final double[] bootSeconds = new double[runs];
    final double[] speeds = new double[runs];
    for (int i = 0; i < runs; i++) {
      final Path disk = Files.createTempFile("ymir", ".ext4");
      Files.copy(Fixtures.path("linux/rootfs.ext4"), disk, StandardCopyOption.REPLACE_EXISTING);
      try (FileBlockStorage storage = FileBlockStorage.open(disk);
          GuestSession guest = boot(storage, engine)) {
        final long start = System.nanoTime();
        guest.expect("# ");
        bootSeconds[i] = (System.nanoTime() - start) / 1e9;
        guest.command(WORK);
        speeds[i] = measure(guest);
        System.out.printf(
            "run %d: shell prompt after %.2f s, then %.0f million instructions per second%n",
            i + 1, bootSeconds[i], speeds[i]);
      } finally {
        Files.delete(disk);
      }
    }
    Arrays.sort(bootSeconds);
    Arrays.sort(speeds);
    System.out.printf("median: %.2f s, %.0f million%n", bootSeconds[runs / 2], speeds[runs / 2]);
  }

  private static GuestSession boot(final FileBlockStorage storage, final Engine engine) {
    return new GuestSession(
        MachineConfiguration.deterministic().withEngine(engine),
        Optional.of(storage),
        new BootImages(
            Fixtures.path("linux/fw_dynamic.bin"),
            Fixtures.path("linux/Image"),
            Optional.empty(),
            "console=ttyS0 root=/dev/vda rw init=/init"));
  }

  private static double measure(final GuestSession guest) {
    final long firstCycle = guest.machine().hart().control().cycles();
    final long start = System.nanoTime();
    guest.command(WORK);
    final long nanos = System.nanoTime() - start;
    return (guest.machine().hart().control().cycles() - firstCycle) * 1e3 / nanos;
  }
}
