package io.github.ghiloufibg.ymir.tests;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.management.ThreadMXBean;
import io.github.ghiloufibg.ymir.cpu.Csr;
import io.github.ghiloufibg.ymir.cpu.Engine;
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
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

/** Every engine must leave the machine exactly as the reference interpreter does. */
class EngineTest {
  private static final MachineConfiguration SMALL =
      MachineConfiguration.deterministic().withRamSize(16L << 20);

  @TestFactory
  Stream<DynamicTest> officialTests() {
    return Fixtures.list("riscv-tests", "rv64").stream()
        .flatMap(
            program ->
                Stream.of(Engine.INTERPRETER, Engine.EAGER_COMPILER)
                    .map(
                        engine ->
                            DynamicTest.dynamicTest(
                                engine + " " + Fixtures.name(program),
                                () -> compareProgram(program, engine))));
  }

  private static void compareProgram(final Path program, final Engine engine) {
    final ElfFile elf = ElfFile.read(program);
    try (Machine tested = new Machine(SMALL.withEngine(engine), value -> {}, Optional.empty());
        Machine reference =
            new Machine(SMALL.withEngine(Engine.REFERENCE), value -> {}, Optional.empty())) {
      elf.loadInto(tested.ram());
      elf.loadInto(reference.ram());
      // Of changing lengths, so that the comparisons fall on all kinds of instructions.
      for (int i = 0; i < 500; i++) {
        tested.run(1 + i * 37 % 193);
        reference.run(1 + i * 37 % 193);
        compareHarts(tested.hart(), reference.hart());
      }
      compareMemory(tested.ram(), reference.ram());
    }
  }

  /** Random programs reach combinations that nobody thought of testing. */
  @ParameterizedTest
  @EnumSource(names = {"INTERPRETER", "EAGER_COMPILER"})
  void randomPrograms(final Engine engine) {
    for (int seed = 0; seed < 150; seed++) {
      try (Machine tested = new Machine(SMALL.withEngine(engine), value -> {}, Optional.empty());
          Machine reference =
              new Machine(SMALL.withEngine(Engine.REFERENCE), value -> {}, Optional.empty())) {
        RandomProgram.load(tested, seed);
        RandomProgram.load(reference, seed);
        for (int i = 0; i < 60; i++) {
          tested.run(1 + i * 7 % 61);
          reference.run(1 + i * 7 % 61);
          assertThat(state(tested.hart())).as("seed %d", seed).isEqualTo(state(reference.hart()));
        }
        compareMemory(tested.ram(), reference.ram());
      }
    }
  }

  @ParameterizedTest
  @Tag("boot")
  @CsvSource({"INTERPRETER, 1", "COMPILER, 1", "EAGER_COMPILER, 1", "COMPILER, 4"})
  void bootingLinux(final Engine engine, final int harts) {
    final MachineConfiguration configuration =
        MachineConfiguration.deterministic().withHarts(harts);
    final BootImages images =
        new BootImages(
            Fixtures.path("linux/fw_dynamic.bin"),
            Fixtures.path("linux/Image"),
            Optional.of(Fixtures.path("linux/initramfs.cpio")),
            "console=ttyS0");
    try (GuestSession fast =
            new GuestSession(configuration.withEngine(engine), Optional.empty(), images);
        GuestSession reference =
            new GuestSession(
                configuration.withEngine(Engine.REFERENCE), Optional.empty(), images)) {
      for (final GuestSession guest : new GuestSession[] {fast, reference}) {
        guest.type("ls -l /bin | md5sum\n");
      }
      for (int i = 0; i < 8000; i++) {
        fast.machine().run(9973);
        reference.machine().run(9973);
        HartsTest.assertSame(fast.machine(), reference.machine(), "slice " + i);
      }
      compareMemory(fast.machine().ram(), reference.machine().ram());
      assertThat(fast.output()).contains("Welcome to Ymir").isEqualTo(reference.output());
    }
  }

  @ParameterizedTest
  @EnumSource
  void executingAllocatesNothing(final Engine engine) {
    try (Machine machine = new Machine(SMALL.withEngine(engine), value -> {}, Optional.empty())) {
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
      machine.run(25_000_000); // Until the JVM has optimised it.
      final long before = allocatedBytes();

      machine.run(5_000_000);
      final long allocated = allocatedBytes() - before;

      assertThat(machine.hart().register(11)).isEqualTo(3_000_000);
      assertThat(allocated).isLessThan(100_000);
    }
  }

  /** The loop replaces its second instruction every time, before executing it. */
  @ParameterizedTest
  @EnumSource
  void codeCanChangeItself(final Engine engine) {
    final int addOne = 0x0015_0513; // addi a0, a0, 1
    final int addTwo = 0x0025_0513; // addi a0, a0, 2
    final int[] loop = {
      0x00B4_A223, // sw a1, 4(s1)
      addOne,
      0x0005_8693, // mv a3, a1
      0x0006_0593, // mv a1, a2
      0x0006_8613, // mv a2, a3
      0xFEDF_F06F // j . - 20
    };
    try (Machine machine = new Machine(SMALL.withEngine(engine), value -> {}, Optional.empty())) {
      for (int i = 0; i < loop.length; i++) {
        machine.ram().write(0x8000_0000L + 4L * i, 4, loop[i]);
      }
      machine.hart().setRegister(9, 0x8000_0000L);
      machine.hart().setRegister(11, addTwo);
      machine.hart().setRegister(12, addOne);

      machine.run(6L * 1000);

      assertThat(machine.hart().register(10)).isEqualTo(1500);
    }
  }

  private static long allocatedBytes() {
    return ManagementFactory.getPlatformMXBean(ThreadMXBean.class)
        .getThreadAllocatedBytes(Thread.currentThread().threadId());
  }

  private static void compareHarts(final Hart fast, final Hart reference) {
    assertThat(state(fast)).isEqualTo(state(reference));
  }

  static long[] state(final Hart hart) {
    final int[] controls = {
      Csr.MSTATUS,
      Csr.MCAUSE,
      Csr.MEPC,
      Csr.SCAUSE,
      Csr.SEPC,
      Csr.STVAL,
      Csr.SATP,
      Csr.MIP,
      Csr.FCSR,
      Csr.CYCLE,
      Csr.INSTRET
    };
    final long[] state = new long[65 + controls.length];
    state[0] = hart.pc();
    for (int i = 1; i < 32; i++) {
      state[i] = hart.register(i);
    }
    state[32] = hart.control().privilege();
    for (int i = 0; i < controls.length; i++) {
      state[33 + i] = hart.control().read(controls[i]);
    }
    for (int i = 0; i < 32; i++) {
      state[33 + controls.length + i] = hart.floatingPointRegister(i);
    }
    return state;
  }

  static void compareMemory(final Ram fast, final Ram reference) {
    final MemorySegment expected = reference.segment();
    assertThat(fast.segment().mismatch(expected)).isEqualTo(-1);
  }
}
