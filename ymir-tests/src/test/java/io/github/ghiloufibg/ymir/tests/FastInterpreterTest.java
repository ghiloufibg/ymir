package io.github.ghiloufibg.ymir.tests;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.management.ThreadMXBean;
import io.github.ghiloufibg.ymir.cpu.Csr;
import io.github.ghiloufibg.ymir.cpu.Hart;
import io.github.ghiloufibg.ymir.machine.BootImages;
import io.github.ghiloufibg.ymir.machine.ElfFile;
import io.github.ghiloufibg.ymir.machine.Machine;
import io.github.ghiloufibg.ymir.machine.MachineConfiguration;
import io.github.ghiloufibg.ymir.memory.Ram;
import java.lang.foreign.MemorySegment;
import java.lang.management.ManagementFactory;
import java.nio.file.Path;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The fast interpreter must leave the machine exactly as the reference interpreter does. */
class FastInterpreterTest {
  private static final MachineConfiguration SMALL =
      MachineConfiguration.deterministic().withRamSize(16L << 20);

  @TestFactory
  Stream<DynamicTest> officialTests() {
    return Fixtures.list("riscv-tests", "rv64").stream()
        .map(
            program ->
                DynamicTest.dynamicTest(Fixtures.name(program), () -> compareProgram(program)));
  }

  private static void compareProgram(final Path program) {
    final ElfFile elf = ElfFile.read(program);
    try (Machine fast = new Machine(SMALL, value -> {}, Optional.empty());
        Machine reference = new Machine(SMALL.withFast(false), value -> {}, Optional.empty())) {
      elf.loadInto(fast.ram());
      elf.loadInto(reference.ram());
      // A prime number, so that the comparisons fall on all kinds of instructions.
      for (int i = 0; i < 500; i++) {
        fast.run(97);
        reference.run(97);
        compareHarts(fast.hart(), reference.hart());
      }
      compareMemory(fast.ram(), reference.ram());
    }
  }

  @Test
  @Tag("boot")
  void booting_linux() {
    final MachineConfiguration configuration = MachineConfiguration.deterministic();
    final BootImages images =
        new BootImages(
            Fixtures.path("linux/fw_dynamic.bin"),
            Fixtures.path("linux/Image"),
            Optional.of(Fixtures.path("linux/initramfs.cpio")),
            "console=ttyS0");
    try (GuestSession fast = new GuestSession(configuration, Optional.empty(), images);
        GuestSession reference =
            new GuestSession(configuration.withFast(false), Optional.empty(), images)) {
      for (final GuestSession guest : new GuestSession[] {fast, reference}) {
        guest.type("ls -l /bin | md5sum\n");
      }
      for (int i = 0; i < 6000; i++) {
        fast.machine().run(9973);
        reference.machine().run(9973);
        compareHarts(fast.machine().hart(), reference.machine().hart());
      }
      compareMemory(fast.machine().ram(), reference.machine().ram());
      assertThat(fast.output()).contains("Welcome to Ymir").isEqualTo(reference.output());
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void executingAllocatesNothing(final boolean fast) {
    try (Machine machine = new Machine(SMALL.withFast(fast), value -> {}, Optional.empty())) {
      final int[] loop = {
        0x4000_0537, // lui a0, 0x40000
        0x0015_151B, // slliw a0, a0, 1
        0x0205_1513, // slli a0, a0, 32
        0x0205_5513, // srli a0, a0, 32, now the start of RAM
        0x4005_3583, // ld a1, 1024(a0)
        0x0015_8593, // addi a1, a1, 1
        0x40B5_3023, // sd a1, 1024(a0)
        0x00B5_362F, // amoadd.d a2, a1, (a0)
        0xC000_2673, // csrr a2, cycle
        0xFDDF_F06F // j . - 36
      };
      for (int i = 0; i < loop.length; i++) {
        machine.ram().write(0x8000_1000L + 4L * i, 4, loop[i]);
      }
      machine.hart().setPc(0x8000_1000L);
      machine.run(5_000_000);
      final long before = allocatedBytes();

      machine.run(5_000_000);

      assertThat(machine.hart().register(11)).isEqualTo(1_000_000);
      assertThat(allocatedBytes() - before).isLessThan(100_000);
    }
  }

  private static long allocatedBytes() {
    return ManagementFactory.getPlatformMXBean(ThreadMXBean.class)
        .getThreadAllocatedBytes(Thread.currentThread().threadId());
  }

  private static void compareHarts(final Hart fast, final Hart reference) {
    assertThat(state(fast)).isEqualTo(state(reference));
  }

  private static long[] state(final Hart hart) {
    final int[] controls = {
      Csr.MSTATUS,
      Csr.MCAUSE,
      Csr.MEPC,
      Csr.SCAUSE,
      Csr.SEPC,
      Csr.STVAL,
      Csr.SATP,
      Csr.MIP,
      Csr.CYCLE,
      Csr.INSTRET
    };
    final long[] state = new long[33 + controls.length];
    state[0] = hart.pc();
    for (int i = 1; i < 32; i++) {
      state[i] = hart.register(i);
    }
    state[32] = hart.control().privilege();
    for (int i = 0; i < controls.length; i++) {
      state[33 + i] = hart.control().read(controls[i]);
    }
    return state;
  }

  private static void compareMemory(final Ram fast, final Ram reference) {
    final MemorySegment expected = reference.segment();
    assertThat(fast.segment().mismatch(expected)).isEqualTo(-1);
  }
}
