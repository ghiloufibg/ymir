package io.github.ghiloufibg.ymir.machine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.ghiloufibg.ymir.core.YmirElfException;
import io.github.ghiloufibg.ymir.memory.Ram;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Path;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

class ElfFileTest {
  private static final long BASE = 0x8000_0000L;

  /** One segment holding the bytes 1, 2, 3, 4, followed by 4 bytes of zeros. */
  private static ByteBuffer validElf() {
    final ByteBuffer elf = ByteBuffer.allocate(124).order(ByteOrder.LITTLE_ENDIAN);
    elf.putInt(0, 0x464C_457F).put(4, (byte) 2).put(5, (byte) 1);
    elf.putShort(18, (short) 243).putLong(24, BASE + 2).putLong(32, 64).putShort(56, (short) 1);
    elf.putInt(64, 1).putLong(72, 120).putLong(88, BASE).putLong(96, 4).putLong(104, 8);
    elf.put(120, new byte[] {1, 2, 3, 4});
    return elf;
  }

  private static void assertRejected(final byte[] bytes, final String message) {
    assertThatThrownBy(() -> ElfFile.parse("test.elf", bytes))
        .isInstanceOf(YmirElfException.class)
        .hasMessageContaining("test.elf")
        .hasMessageContaining(message);
  }

  @Test
  void loads_segments_and_clears_the_rest() {
    try (Ram ram = new Ram(BASE, 4096)) {
      ram.write(BASE, 8, -1);

      final ElfFile elf = ElfFile.parse("test.elf", validElf().array());
      elf.loadInto(ram);

      assertThat(elf.entry()).isEqualTo(BASE + 2);
      assertThat(ram.read(BASE, 8)).isEqualTo(0x0403_0201L);
    }
  }

  @Test
  void rejects_a_file_that_is_not_elf() {
    assertRejected(new byte[200], "is not an ELF file");
  }

  @Test
  void rejects_another_architecture() {
    assertRejected(validElf().putShort(18, (short) 62).array(), "RISC-V");
  }

  @Test
  void rejects_every_truncation() {
    final byte[] elf = validElf().array();
    for (int length = 0; length < elf.length; length++) {
      assertRejected(Arrays.copyOf(elf, length), "is truncated");
    }
  }

  @Test
  void rejects_offsets_that_overflow() {
    assertRejected(validElf().putLong(72, Long.MAX_VALUE).array(), "segment 0 lies outside");
    assertRejected(validElf().putLong(32, -8).array(), "program header table lies outside");
  }

  @Test
  void rejects_a_segment_smaller_in_memory_than_in_the_file() {
    assertRejected(validElf().putLong(104, 2).array(), "larger in the file than in memory");
  }

  @Test
  void rejects_a_file_with_nothing_to_load() {
    assertRejected(validElf().putInt(64, 0).array(), "nothing to load");
  }

  @Test
  void rejects_segments_outside_ram() {
    final ElfFile elf = ElfFile.parse("test.elf", validElf().putLong(88, 0x1000).array());
    try (Ram ram = new Ram(BASE, 4096)) {
      assertThatThrownBy(() -> elf.loadInto(ram))
          .isInstanceOf(YmirElfException.class)
          .hasMessageContaining("0x1000, outside the RAM");
    }
  }

  @Test
  void reports_a_missing_file() {
    assertThatThrownBy(() -> ElfFile.read(Path.of("missing.elf")))
        .isInstanceOf(YmirElfException.class)
        .hasMessageContaining("missing.elf");
  }
}
