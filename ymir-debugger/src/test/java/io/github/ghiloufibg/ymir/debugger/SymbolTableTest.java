package io.github.ghiloufibg.ymir.debugger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.ghiloufibg.ymir.core.YmirImageException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SymbolTableTest {
  @TempDir private Path directory;

  private SymbolTable read(final String content) throws IOException {
    return SymbolTable.readSystemMap(Files.writeString(directory.resolve("map"), content));
  }

  @Test
  void finds_names_and_nearest_symbols() throws IOException {
    final SymbolTable symbols =
        read("0000000000001000 T low\nffffffff80000000 T start\nffffffff80000100 t next\n");

    assertThat(symbols.address("start")).hasValue(0xFFFF_FFFF_8000_0000L);
    assertThat(symbols.address("missing")).isEmpty();
    assertThat(symbols.describe(0xFFFF_FFFF_8000_0000L)).isEqualTo("0xffffffff80000000 <start>");
    assertThat(symbols.describe(0xFFFF_FFFF_8000_0010L)).endsWith("<start+0x10>");
    assertThat(symbols.describe(0x1004)).endsWith("<low+0x4>");
    assertThat(symbols.describe(0x10)).isEqualTo("0x0000000000000010");
  }

  @Test
  void rejects_other_files() {
    assertThatThrownBy(() -> read("hello\n")).isInstanceOf(YmirImageException.class);
    assertThatThrownBy(() -> read("xyz T name\n")).isInstanceOf(YmirImageException.class);
    assertThatThrownBy(() -> SymbolTable.readSystemMap(directory.resolve("none")))
        .isInstanceOf(YmirImageException.class);
  }
}
