package io.github.ghiloufibg.ymir.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.ghiloufibg.ymir.debugger.Debugger;
import io.github.ghiloufibg.ymir.debugger.SymbolTable;
import io.github.ghiloufibg.ymir.machine.BootImages;
import io.github.ghiloufibg.ymir.machine.MachineConfiguration;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Debugs a booting kernel, and checks that the kernel cannot tell. */
@Tag("boot")
class DebuggerBootTest {
  private static final BootImages LINUX =
      new BootImages(
          Fixtures.path("linux/fw_dynamic.bin"),
          Fixtures.path("linux/Image"),
          Optional.of(Fixtures.path("linux/initramfs.cpio")),
          "console=ttyS0");

  /** Most of the way to the prompt. */
  private static final long COMPARED_CYCLES = 35_000_000;

  private final SymbolTable symbols = SymbolTable.readSystemMap(Fixtures.path("linux/System.map"));

  @Test
  void stops_at_a_kernel_symbol_without_changing_the_boot() {
    final String undisturbed;
    try (GuestSession guest = session()) {
      final TraceFingerprint fingerprint = listen(guest);
      runToComparison(guest);
      undisturbed = fingerprint.toString();
    }

    try (GuestSession guest = session()) {
      final Debugger debugger = new Debugger(guest.machine());
      final TraceFingerprint fingerprint = listen(guest);
      final long startKernel = symbols.address("start_kernel").orElseThrow();
      debugger.addBreakpoint(startKernel);

      final Debugger.Stop stop = debugger.resume(1_000_000_000L);
      assertThat(stop.atBreakpoint()).isTrue();
      assertThat(stop.pc()).isEqualTo(startKernel);
      assertThat(debugger.physicalAddress(startKernel).orElseThrow())
          .isBetween(0x8020_0000L, 0x9000_0000L);
      assertThat(text(debugger, symbols.address("linux_banner").orElseThrow(), 20))
          .isEqualTo("Linux version 6.12.0");

      debugger.step();
      assertThat(guest.machine().hart().pc()).isNotEqualTo(startKernel);
      debugger.removeBreakpoint(startKernel);

      runToComparison(guest);
      assertThat(fingerprint).hasToString(undisturbed);
      guest.expect("# ");
    }
  }

  private static GuestSession session() {
    return new GuestSession(MachineConfiguration.deterministic(), Optional.empty(), LINUX);
  }

  private static TraceFingerprint listen(final GuestSession guest) {
    final TraceFingerprint fingerprint = new TraceFingerprint(guest.machine().hart());
    guest.machine().hart().setListener(fingerprint);
    return fingerprint;
  }

  private static void runToComparison(final GuestSession guest) {
    guest.machine().run(COMPARED_CYCLES - guest.machine().hart().control().cycles());
  }

  private static String text(final Debugger debugger, final long address, final int length) {
    final byte[] bytes = new byte[length];
    for (int i = 0; i < length; i++) {
      bytes[i] = (byte) debugger.readByte(address + i).orElseThrow();
    }
    return new String(bytes, StandardCharsets.US_ASCII);
  }
}
