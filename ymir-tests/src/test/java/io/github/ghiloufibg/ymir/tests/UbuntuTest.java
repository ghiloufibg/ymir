package io.github.ghiloufibg.ymir.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.ghiloufibg.ymir.devices.BlockStorage;
import io.github.ghiloufibg.ymir.devices.FileBlockStorage;
import io.github.ghiloufibg.ymir.machine.BootImages;
import io.github.ghiloufibg.ymir.machine.MachineConfiguration;
import io.github.ghiloufibg.ymir.machine.StopReason;
import java.util.Optional;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Boots Ubuntu Server as published, whose programs all use the hard-float ABI. */
@Tag("boot")
class UbuntuTest {
  private static final MachineConfiguration MACHINE =
      MachineConfiguration.deterministic().withRamSize(1L << 30);
  private static final long MAX_CYCLES = 20_000_000_000L;

  /** Only the basic system, with a shell on the console that needs no password. */
  private static final BootImages UBUNTU =
      new BootImages(
          Fixtures.path("linux/fw_dynamic.bin"),
          Fixtures.path("ubuntu/Image"),
          Optional.of(Fixtures.path("ubuntu/initrd")),
          "console=ttyS0 root=LABEL=cloudimg-rootfs rw apparmor=0 cloud-init=disabled"
              + " systemd.unit=basic.target systemd.debug_shell=ttyS0");

  @Test
  void ubuntu_boots_computes_and_powers_off() {
    try (BlockStorage disk =
            new OverlayStorage(FileBlockStorage.open(Fixtures.path("ubuntu/root.img")));
        GuestSession guest = new GuestSession(MACHINE, Optional.of(disk), UBUNTU, MAX_CYCLES)) {
      guest.expect("Reached target \u001b[0;1;39mbasic.target");
      guest.type("\n");
      guest.expect("# ");

      assertThat(guest.command("cat /etc/os-release")).contains("Ubuntu 24.04");
      assertThat(guest.command("grep isa /proc/cpuinfo")).contains("rv64imafdc");
      // A plain loop, since Python's sum() corrects its rounding errors.
      final String script = "s = 0.0; exec('for k in range(1, 5001): s += 1 / k**0.5'); print(s)";
      assertThat(guest.command("python3 -c \"" + script + "\""))
          .contains(Double.toString(sumOfInverseRoots()));
      guest.type("systemctl poweroff\n");
      assertThat(guest.runUntilStopped()).isEqualTo(StopReason.POWER_OFF);
    }
  }

  private static double sumOfInverseRoots() {
    double sum = 0;
    for (int k = 1; k <= 5000; k++) {
      sum += 1 / Math.sqrt(k);
    }
    return sum;
  }
}
