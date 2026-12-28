package io.github.ghiloufibg.ymir.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.ghiloufibg.ymir.machine.ElfFile;
import io.github.ghiloufibg.ymir.machine.MachineConfiguration;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/** The architecture conformance suite: the memory each test leaves must match Spike's. */
class ArchitectureTest {
  private static final MachineConfiguration MACHINE =
      MachineConfiguration.deterministic().withRamSize(16L << 20);

  @TestFactory
  Stream<DynamicTest> signatures() {
    return Fixtures.list("arch-tests", "I-", "M-", "A-", "C-", "Zifencei-", "F-", "D-").stream()
        .filter(file -> Fixtures.name(file).endsWith(".elf"))
        .map(
            program ->
                DynamicTest.dynamicTest(Fixtures.name(program), () -> compareSignature(program)));
  }

  private static void compareSignature(final Path program) throws IOException {
    final Path reference =
        program.resolveSibling(Fixtures.name(program).replace(".elf", ".signature"));
    final List<String> expected = Files.readAllLines(reference);
    final ElfFile elf = ElfFile.read(program);
    final long begin = elf.symbol("begin_signature").orElseThrow();
    final long end = elf.symbol("end_signature").orElseThrow();
    final List<String> actual = new ArrayList<>();

    TestProgram.run(
        program,
        MACHINE,
        ram -> {
          for (long address = begin; address < end; address += 8) {
            actual.add("%016x".formatted(ram.read(address, 8)));
          }
        });

    assertThat(actual).isNotEmpty().isEqualTo(expected);
  }
}
