package io.github.ghiloufibg.ymir.debugger;

import io.github.ghiloufibg.ymir.core.YmirImageException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.TreeMap;

/** Names of guest addresses. Addresses compare as unsigned, since kernels live at the top. */
public final class SymbolTable {
  private final Map<String, Long> addresses;
  private final TreeMap<Long, String> names = new TreeMap<>(Long::compareUnsigned);

  public SymbolTable(final Map<String, Long> addresses) {
    this.addresses = Map.copyOf(addresses);
    addresses.forEach((name, address) -> names.merge(address, name, SymbolTable::preferred));
  }

  /** Of several names for one address, a stable choice. */
  private static String preferred(final String a, final String b) {
    return a.compareTo(b) <= 0 ? a : b;
  }

  public static SymbolTable empty() {
    return new SymbolTable(Map.of());
  }

  /** Reads a kernel's System.map: an address, a type and a name per line. */
  public static SymbolTable readSystemMap(final Path path) {
    try {
      final List<String> lines = Files.readAllLines(path);
      final Map<String, Long> symbols = new HashMap<>();
      for (final String line : lines) {
        final String[] fields = line.split(" ");
        if (fields.length != 3) {
          throw new YmirImageException("Not a System.map file: " + path);
        }
        symbols.putIfAbsent(fields[2], Long.parseUnsignedLong(fields[0], 16));
      }
      return new SymbolTable(symbols);
    } catch (final IOException e) {
      throw new YmirImageException("Cannot read symbols from " + path, e);
    } catch (final NumberFormatException e) {
      throw new YmirImageException("Not a System.map file: " + path, e);
    }
  }

  public OptionalLong address(final String name) {
    final Long address = addresses.get(name);
    return address == null ? OptionalLong.empty() : OptionalLong.of(address);
  }

  /** The address in hexadecimal, followed by the symbol it lies in, if there is one. */
  public String describe(final long address) {
    final Map.Entry<Long, String> symbol = names.floorEntry(address);
    final String hex = "0x%016x".formatted(address);
    if (symbol == null) {
      return hex;
    }
    final long offset = address - symbol.getKey();
    return offset == 0
        ? "%s <%s>".formatted(hex, symbol.getValue())
        : "%s <%s+0x%x>".formatted(hex, symbol.getValue(), offset);
  }
}
