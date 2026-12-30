package io.github.ghiloufibg.ymir.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.ghiloufibg.ymir.debugger.Debugger;
import io.github.ghiloufibg.ymir.debugger.SymbolTable;
import io.github.ghiloufibg.ymir.machine.BootImages;
import io.github.ghiloufibg.ymir.machine.MachineConfiguration;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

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
  private static final long COMPARED_CYCLES = 45_000_000;

  private final SymbolTable symbols = SymbolTable.readSystemMap(Fixtures.path("linux/System.map"));

  @ParameterizedTest
  @ValueSource(ints = {1, 4})
  void stopsAtAKernelSymbolWithoutChangingTheBoot(final int harts) {
    final String undisturbed;
    try (GuestSession guest = session(harts)) {
      final TraceFingerprint fingerprint = TraceFingerprint.of(guest.machine());
      runToComparison(guest);
      undisturbed = fingerprint.toString();
    }

    try (GuestSession guest = session(harts)) {
      final Debugger debugger = new Debugger(guest.machine());
      final TraceFingerprint fingerprint = TraceFingerprint.of(guest.machine());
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

  private static GuestSession session(final int harts) {
    return new GuestSession(
        MachineConfiguration.deterministic().withHarts(harts), Optional.empty(), LINUX);
  }

  private static void runToComparison(final GuestSession guest) {
    guest.machine().run(COMPARED_CYCLES - guest.machine().cycles());
  }

  private static String text(final Debugger debugger, final long address, final int length) {
    final byte[] bytes = new byte[length];
    for (int i = 0; i < length; i++) {
      bytes[i] = (byte) debugger.readByte(address + i).orElseThrow();
    }
    return new String(bytes, StandardCharsets.US_ASCII);
  }
}
