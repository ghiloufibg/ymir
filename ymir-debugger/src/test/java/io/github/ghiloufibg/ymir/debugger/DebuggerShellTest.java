package io.github.ghiloufibg.ymir.debugger;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.ghiloufibg.ymir.cpu.Engine;
import io.github.ghiloufibg.ymir.machine.Machine;
import io.github.ghiloufibg.ymir.machine.MachineConfiguration;
import io.github.ghiloufibg.ymir.machine.SnapshotReader;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.io.StringReader;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DebuggerShellTest {
  private static final long BASE = 0x8000_0000L;

  private static final MachineConfiguration SMALL =
      MachineConfiguration.deterministic().withRamSize(1L << 20);

  private Machine machine = new Machine(SMALL, value -> {}, Optional.empty());

  @BeforeEach
  void loadProgram() {
    machine.ram().write(BASE, 4, 0x0010_0513); // li a0, 1
    machine.ram().write(BASE + 4, 4, 0x0015_0513); // addi a0, a0, 1
    machine.ram().write(BASE + 8, 4, 0xFFDF_F06F); // j . - 4
    machine.ram().write(BASE + 16, 8, 0x4142_4344L);
  }

  @AfterEach
  void closeMachine() {
    machine.close();
  }

  private String run(final String... commands) {
    final ByteArrayOutputStream output = new ByteArrayOutputStream();
    new DebuggerShell(
            machine,
            new SymbolTable(Map.of("start", BASE, "loop", BASE + 4)),
            new BufferedReader(new StringReader(String.join("\n", commands))),
            new PrintStream(output))
        .run();
    return output.toString();
  }

  @Test
  void stops_at_a_breakpoint_each_time_around() {
    run("break loop", "continue", "continue", "continue");

    assertThat(machine.hart().pc()).isEqualTo(BASE + 4);
    assertThat(machine.hart().register(10)).isEqualTo(3);
  }

  @Test
  void shows_every_hart() {
    machine.close();
    machine = new Machine(SMALL.withHarts(2), value -> {}, Optional.empty());
    loadProgram();
    machine.harts().get(1).setPc(BASE + 8);
    machine.harts().get(1).setRegister(10, 0x77);

    assertThat(run("step", "hart 1", "registers", "hart 2", "step", "hart"))
        .contains("hart 0  0x0000000080000004 <loop>")
        .contains("  hart 0  0x0000000080000004 <loop>%n* hart 1  0x0000000080000008".formatted())
        .contains("a0   0x0000000000000077")
        .contains("There is no hart 2")
        .contains("* hart 0  0x0000000080000008"); // Looking at one does not let it run.
  }

  @Test
  void saves_the_machine(@TempDir final Path directory) {
    final Path snapshot = directory.resolve("snapshot");

    assertThat(run("step 2", "save " + snapshot)).contains("Saved to " + snapshot);
    try (SnapshotReader reader = SnapshotReader.open(snapshot);
        Machine restored = reader.restore(Engine.COMPILER, value -> {}, Optional.empty())) {
      assertThat(restored.hart().register(10)).isEqualTo(2);
    }
    assertThat(run("save", "save " + directory.resolve("none/snapshot")))
        .contains("A file name is needed")
        .contains("Cannot save the machine to");
  }

  @Test
  void a_deleted_breakpoint_no_longer_stops() {
    assertThat(run("b loop", "breakpoints", "delete loop", "delete loop", "c 1000"))
        .contains("0x0000000080000004 <loop>")
        .contains("Deleted")
        .contains("There is no breakpoint there")
        .contains("Stopped: CYCLE_LIMIT");
  }

  @Test
  void steps_and_shows_instructions() {
    assertThat(run("step 2", "registers"))
        .contains("<loop>: 00150513  addi       a0, a0, 1")
        .contains("<loop+0x4>: ffdff06f  jal        zero, 0x0000000080000004 <loop>")
        .contains("a0   0x0000000000000002");
  }

  @Test
  void shows_floating_point_registers() {
    machine.hart().setFloatingPointRegister(10, Double.doubleToRawLongBits(0.5));
    machine.hart().setFloatingPointRegister(11, 0xFFFF_FFFF_3FC0_0000L);

    assertThat(run("floating"))
        .contains("fa0  0x3fe0000000000000  0.5")
        .contains("fa1  0xffffffff3fc00000  1.5f");
  }

  @Test
  void shows_memory_and_control_registers() {
    assertThat(run("memory 0x80000010 8", "physical 0x0 4", "control misa", "list start 1"))
        .contains("44 43 42 41 00 00 00 00")
        .contains("DCBA....")
        .contains("-- -- -- --")
        .contains("misa       0x800000000014112d")
        .contains("<start>: 00100513  addi       a0, zero, 1");
  }

  @Test
  void explains_mistakes_and_goes_on() {
    assertThat(run("fly", "break", "break nowhere", "control xyz", "memory", "help"))
        .contains("Unknown command: fly")
        .contains("An address or a symbol is needed")
        .contains("Neither a number nor a known symbol: nowhere")
        .contains("Unknown control register: xyz")
        .contains("stop before the instruction");
  }

  @Test
  void quitting_ends_the_session() {
    assertThat(run("quit", "step")).doesNotContain("<loop>");
  }

  @Test
  void the_session_ends_when_the_guest_powers_off() {
    machine.ram().write(BASE, 4, 0x00B5_2023); // sw a1, 0(a0)
    machine.hart().setRegister(10, 0x10_0000);
    machine.hart().setRegister(11, 0x5555);

    assertThat(run("continue", "registers")).contains("POWER_OFF").doesNotContain("sp ");
  }
}
