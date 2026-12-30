package io.github.ghiloufibg.ymir.console;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.ghiloufibg.ymir.core.YmirConfigurationException;
import io.github.ghiloufibg.ymir.cpu.Engine;
import io.github.ghiloufibg.ymir.machine.ClockMode;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

class OptionsTest {
  private static Options parse(final String line) {
    return Options.parse(List.of(line.split(" ")));
  }

  private static void assertRejected(final String line, final String message) {
    assertThatThrownBy(() -> parse(line))
        .isInstanceOf(YmirConfigurationException.class)
        .hasMessageContaining(message);
  }

  @Test
  void has_sensible_defaults() {
    final Options options = parse("--firmware fw --kernel Image");

    assertThat(options.images().orElseThrow().kernel()).isEqualTo(Path.of("Image"));
    assertThat(options.images().orElseThrow().commandLine()).isEqualTo("console=ttyS0");
    assertThat(options.machine().ramSize()).isEqualTo(256L << 20);
    assertThat(options.machine().clockMode()).isEqualTo(ClockMode.REAL_TIME);
    assertThat(options.debug()).isFalse();
    assertThat(options.network()).isFalse();
  }

  @Test
  void a_disk_becomes_the_root_file_system() {
    final Options options = parse("--firmware fw --kernel Image --disk d --memory 64");

    assertThat(options.disk()).contains(Path.of("d"));
    assertThat(options.images().orElseThrow().commandLine()).contains("root=/dev/vda");
    assertThat(options.machine().ramSize()).isEqualTo(64L << 20);
  }

  @Test
  void the_number_of_harts_is_limited() {
    assertThat(parse("--firmware fw --kernel Image").machine().harts()).isEqualTo(1);
    assertThat(parse("--firmware fw --kernel Image --harts 8").machine().harts()).isEqualTo(8);
    assertRejected("--firmware fw --kernel Image --harts 0", "between 1 and 8 harts");
    assertRejected("--firmware fw --kernel Image --harts 9", "between 1 and 8 harts");
    assertRejected("--firmware fw --kernel Image --harts two", "Not a number of harts: two");
  }

  @Test
  void a_network_needs_real_time() {
    assertThat(parse("--firmware fw --kernel Image --network").network()).isTrue();
    assertRejected(
        "--firmware fw --kernel Image --network --deterministic",
        "--network cannot be used with --deterministic");
  }

  @Test
  void compiling_can_be_turned_off() {
    assertThat(parse("--firmware fw --kernel Image").machine().engine()).isEqualTo(Engine.COMPILER);
    assertThat(parse("--firmware fw --kernel Image --interpret").machine().engine())
        .isEqualTo(Engine.INTERPRETER);
  }

  @Test
  void a_snapshot_needs_no_images() {
    final Options options = parse("--restore old --snapshot new --disk d");

    assertThat(options.restore()).contains(Path.of("old"));
    assertThat(options.snapshot()).isEqualTo(Path.of("new"));
    assertThat(options.images()).isEmpty();
    assertThat(parse("--restore old --firmware fw --kernel Image").images()).isPresent();
  }

  @Test
  void a_snapshot_decides_what_the_machine_is() {
    assertRejected("--restore s --memory 64", "come from the snapshot");
    assertRejected("--restore s --deterministic", "come from the snapshot");
    assertRejected("--restore s --network", "come from the snapshot");
    assertRejected("--restore s --harts 2", "come from the snapshot");
    assertRejected("--restore s --kernel Image", "--firmware and --kernel are needed");
    assertThat(Main.run(List.of("--restore", "missing"))).isEqualTo(1);
  }

  @Test
  void reports_mistakes() {
    assertRejected("--kernel Image", "--firmware and --kernel are needed");
    assertRejected("--kernel", "--kernel needs a value");
    assertRejected("--colour", "Unknown option: --colour");
    assertRejected("--memory lots", "Not a memory size");
    assertRejected("--firmware a --kernel b --memory 0", "RAM must be between");
  }

  @Test
  void mistakes_and_missing_files_have_exit_codes() {
    assertThat(Main.run(List.of("--colour"))).isEqualTo(2);
    assertThat(Main.run(List.of("--firmware", "missing", "--kernel", "missing"))).isEqualTo(1);
  }
}
