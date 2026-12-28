package io.github.ghiloufibg.ymir.machine;

import io.github.ghiloufibg.ymir.core.PhysicalMemory;
import io.github.ghiloufibg.ymir.core.YmirElfException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;

/** A statically linked 64-bit little-endian RISC-V executable. */
public final class ElfFile {
  private static final int MAGIC = 0x464C_457F;
  private static final int HEADER_SIZE = 64;
  private static final int CLASS_64 = 2;
  private static final int LITTLE_ENDIAN = 1;
  private static final int MACHINE_RISCV = 243;
  private static final int PROGRAM_HEADER_SIZE = 56;
  private static final int SECTION_HEADER_SIZE = 64;
  private static final int SYMBOL_SIZE = 24;
  private static final int LOADABLE = 1;
  private static final int SYMBOL_TABLE = 2;

  private record Segment(long address, ByteBuffer data, long memorySize) {}

  private final String name;
  private final ByteBuffer content;
  private final long entry;
  private final List<Segment> segments;
  private final Map<String, Long> symbols;

  private ElfFile(final String name, final ByteBuffer content) {
    this.name = name;
    this.content = content;
    requireRange(0, HEADER_SIZE, "header");
    requireSupported();
    this.entry = content.getLong(24);
    this.segments = readSegments();
    this.symbols = Collections.unmodifiableMap(readSymbols());
  }

  public static ElfFile read(final Path path) {
    try {
      return parse(path.toString(), Files.readAllBytes(path));
    } catch (final IOException e) {
      throw new YmirElfException("Cannot read " + path, e);
    }
  }

  public static ElfFile parse(final String name, final byte[] bytes) {
    return new ElfFile(name, ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN));
  }

  private void requireSupported() {
    if (content.getInt(0) != MAGIC) {
      throw failure("is not an ELF file");
    }
    if (content.get(4) != CLASS_64
        || content.get(5) != LITTLE_ENDIAN
        || content.getShort(18) != MACHINE_RISCV) {
      throw failure("is not a 64-bit little-endian RISC-V executable");
    }
  }

  private YmirElfException failure(final String problem) {
    return new YmirElfException(name + " " + problem);
  }

  private void requireRange(final long offset, final long length, final String what) {
    if (offset < 0 || length < 0 || length > content.limit() || offset > content.limit() - length) {
      throw failure("is truncated: its " + what + " lies outside the file");
    }
  }

  private List<Segment> readSegments() {
    final long table = content.getLong(32);
    final int count = Short.toUnsignedInt(content.getShort(56));
    requireRange(table, (long) count * PROGRAM_HEADER_SIZE, "program header table");
    final List<Segment> result = new ArrayList<>();
    for (int i = 0; i < count; i++) {
      final int header = (int) table + i * PROGRAM_HEADER_SIZE;
      if (content.getInt(header) == LOADABLE) {
        final long offset = content.getLong(header + 8);
        final long fileSize = content.getLong(header + 32);
        final long memorySize = content.getLong(header + 40);
        requireRange(offset, fileSize, "segment " + i);
        if (memorySize < fileSize) {
          throw failure("has a segment larger in the file than in memory");
        }
        result.add(
            new Segment(
                content.getLong(header + 24),
                content.slice((int) offset, (int) fileSize),
                memorySize));
      }
    }
    if (result.isEmpty()) {
      throw failure("has nothing to load");
    }
    return List.copyOf(result);
  }

  private Map<String, Long> readSymbols() {
    final long table = content.getLong(40);
    final int count = Short.toUnsignedInt(content.getShort(60));
    requireRange(table, (long) count * SECTION_HEADER_SIZE, "section header table");
    final Map<String, Long> result = new HashMap<>();
    for (int i = 0; i < count; i++) {
      final int header = (int) table + i * SECTION_HEADER_SIZE;
      if (content.getInt(header + 4) == SYMBOL_TABLE) {
        final int stringsIndex = content.getInt(header + 40);
        if (stringsIndex < 0 || stringsIndex >= count) {
          throw failure("has a symbol table without names");
        }
        final int stringsHeader = (int) table + stringsIndex * SECTION_HEADER_SIZE;
        readSymbolTable(sectionData(header), sectionData(stringsHeader), result);
      }
    }
    return result;
  }

  private ByteBuffer sectionData(final int header) {
    final long offset = content.getLong(header + 24);
    final long size = content.getLong(header + 32);
    requireRange(offset, size, "section data");
    return content.slice((int) offset, (int) size).order(ByteOrder.LITTLE_ENDIAN);
  }

  private void readSymbolTable(
      final ByteBuffer table, final ByteBuffer strings, final Map<String, Long> result) {
    for (int at = 0; at + SYMBOL_SIZE <= table.limit(); at += SYMBOL_SIZE) {
      final String symbol = string(strings, table.getInt(at));
      if (!symbol.isEmpty()) {
        result.putIfAbsent(symbol, table.getLong(at + 8));
      }
    }
  }

  private String string(final ByteBuffer strings, final int start) {
    if (start < 0 || start >= strings.limit()) {
      throw failure("has a symbol name outside its string table");
    }
    int end = start;
    while (end < strings.limit() && strings.get(end) != 0) {
      end++;
    }
    final byte[] bytes = new byte[end - start];
    strings.get(start, bytes);
    return new String(bytes, StandardCharsets.UTF_8);
  }

  public long entry() {
    return entry;
  }

  public Map<String, Long> symbols() {
    return symbols;
  }

  public OptionalLong symbol(final String symbol) {
    final Long address = symbols.get(symbol);
    return address == null ? OptionalLong.empty() : OptionalLong.of(address);
  }

  /** Copies the segments to their physical addresses and clears the rest of each. */
  public void loadInto(final PhysicalMemory memory) {
    for (final Segment segment : segments) {
      if (!memory.contains(segment.address, segment.memorySize)) {
        throw failure(
            "needs memory at 0x%x, outside the RAM of the machine".formatted(segment.address));
      }
      memory.writeBytes(segment.address, segment.data.duplicate());
      final long bss = segment.address + segment.data.limit();
      final long end = segment.address + segment.memorySize;
      for (long address = bss; address < end; address++) {
        memory.write(address, 1, 0);
      }
    }
  }
}
