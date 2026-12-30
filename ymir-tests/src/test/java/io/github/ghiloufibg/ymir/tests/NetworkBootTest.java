package io.github.ghiloufibg.ymir.tests;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.ghiloufibg.ymir.cpu.Engine;
import io.github.ghiloufibg.ymir.devices.NetworkLink;
import io.github.ghiloufibg.ymir.machine.BootImages;
import io.github.ghiloufibg.ymir.machine.ClockMode;
import io.github.ghiloufibg.ymir.machine.Machine;
import io.github.ghiloufibg.ymir.machine.MachineConfiguration;
import io.github.ghiloufibg.ymir.machine.SnapshotReader;
import io.github.ghiloufibg.ymir.machine.SnapshotWriter;
import io.github.ghiloufibg.ymir.machine.StopReason;
import io.github.ghiloufibg.ymir.network.UserNetwork;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;
import java.util.Random;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Linux exchanges files with a web server on this computer. */
@Tag("boot")
@Timeout(value = 120, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class NetworkBootTest {
  private static final MachineConfiguration MACHINE =
      MachineConfiguration.deterministic().withClockMode(ClockMode.REAL_TIME);
  private static final long MAX_CYCLES = 20_000_000_000L;
  private static final BootImages LINUX =
      new BootImages(
          Fixtures.path("linux/fw_dynamic.bin"),
          Fixtures.path("linux/Image"),
          Optional.of(Fixtures.path("linux/initramfs.cpio")),
          "console=ttyS0");

  @TempDir private Path directory;
  private final byte[] file = new byte[5_000_000];
  private final AtomicReference<byte[]> uploaded = new AtomicReference<>();
  private HttpServer server;

  @BeforeEach
  void startServer() throws IOException {
    new Random(1).nextBytes(file);
    server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    server.createContext("/file", exchange -> answer(exchange, file));
    server.createContext(
        "/upload",
        exchange -> {
          uploaded.set(exchange.getRequestBody().readAllBytes());
          answer(exchange, "received\n".getBytes());
        });
    server.start();
  }

  @AfterEach
  void stopServer() {
    server.stop(0);
  }

  private static void answer(final HttpExchange exchange, final byte[] content) throws IOException {
    exchange.sendResponseHeaders(200, content.length);
    exchange.getResponseBody().write(content);
    exchange.close();
  }

  private String url(final String path) {
    return "http://10.0.2.2:" + server.getAddress().getPort() + path;
  }

  private static String checksum(final byte[] content) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
    } catch (final NoSuchAlgorithmException e) {
      throw new AssertionError(e);
    }
  }

  private static GuestSession boot(final NetworkLink link) {
    final GuestSession guest =
        new GuestSession(MACHINE, Optional.empty(), Optional.of(link), LINUX, MAX_CYCLES);
    guest.expect("# ");
    return guest;
  }

  /** As text, since the guest's wget stops at the first zero byte. */
  private void assertUploads(final GuestSession guest) {
    final String sum = guest.command("base64 file > text; sha256sum text").substring(0, 64);
    assertThat(guest.command("wget -q -O - --post-file=text " + url("/upload")))
        .contains("received");
    assertThat(uploaded.get()).hasSizeGreaterThan(1_000_000);
    assertThat(checksum(uploaded.get())).isEqualTo(sum);
  }

  private void assertDownloads(final GuestSession guest) {
    assertThat(guest.command("wget -q -O file " + url("/file") + "; sha256sum file"))
        .contains(checksum(file));
  }

  @Test
  void linux_finds_its_way_and_downloads_a_file() {
    try (GuestSession guest = boot(UserNetwork.start())) {
      assertThat(guest.command("ifconfig eth0"))
          .contains("52:54:00:12:34:56")
          .contains("addr:10.0.2.15");
      assertThat(guest.command("route -n")).contains("10.0.2.2");
      assertThat(guest.command("nslookup localhost")).contains("Address: 127.0.0.1");
      assertDownloads(guest);
      guest.type("poweroff -f\n");
      assertThat(guest.runUntilStopped()).isIn(StopReason.INTERRUPTED, StopReason.POWER_OFF);
    }
  }

  @Test
  void linux_uploads_a_file() {
    try (GuestSession guest = boot(UserNetwork.start())) {
      guest.command("dd if=/dev/urandom of=file bs=1M count=3 2>/dev/null");
      assertUploads(guest);
    }
  }

  @Test
  void files_arrive_complete_although_frames_get_lost() {
    final LossyCable cable = new LossyCable(UserNetwork.start());
    try (GuestSession guest = boot(cable)) {
      assertDownloads(guest);
      assertUploads(guest);
      assertThat(cable.lost()).isGreaterThan(20);
    }
  }

  @Test
  void a_missing_server_and_an_unknown_name_are_reported() {
    server.stop(0);
    try (GuestSession guest = boot(UserNetwork.start())) {
      assertThat(guest.command("wget -O - " + url("/file"))).contains("Connection refused");
      assertThat(guest.command("wget -O - http://name.invalid/")).contains("bad address");
    }
  }

  @Test
  void a_restored_machine_can_use_the_network() {
    final Path snapshot = directory.resolve("machine.snapshot");
    final StringBuilder output = new StringBuilder();
    try (GuestSession guest = boot(UserNetwork.start())) {
      SnapshotWriter.save(guest.machine(), snapshot);
    }

    try (SnapshotReader reader = SnapshotReader.open(snapshot);
        Machine machine =
            reader.restore(
                Engine.COMPILER,
                value -> output.append((char) value),
                Optional.empty(),
                Optional.of(UserNetwork.start()))) {
      final String command = "wget -q -O - " + url("/file") + " | sha256sum; poweroff -f\n";
      command.chars().forEach(value -> machine.type((byte) value));

      assertThat(machine.run(MAX_CYCLES)).isEqualTo(StopReason.POWER_OFF);
    }
    assertThat(output).contains(checksum(file));
  }
}
