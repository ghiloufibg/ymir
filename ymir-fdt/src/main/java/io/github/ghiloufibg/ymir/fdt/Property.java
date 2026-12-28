package io.github.ghiloufibg.ymir.fdt;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** A device tree property. The factory methods encode the usual kinds of value. */
public sealed interface Property {
  String name();

  byte[] value();

  /** 32-bit big-endian numbers. */
  record Cells(String name, int... cells) implements Property {
    @Override
    public byte[] value() {
      final ByteBuffer buffer = ByteBuffer.allocate(4 * cells.length);
      for (final int cell : cells) {
        buffer.putInt(cell);
      }
      return buffer.array();
    }
  }

  /** NUL-terminated strings. */
  record Text(String name, String... strings) implements Property {
    @Override
    public byte[] value() {
      return Stream.of(strings)
          .map(string -> string + '\0')
          .collect(Collectors.joining())
          .getBytes(StandardCharsets.US_ASCII);
    }
  }

  /** Raw bytes, or none for a property whose presence is its meaning. */
  record Bytes(String name, byte... value) implements Property {}

  static Property cells(final String name, final int... cells) {
    return new Cells(name, cells);
  }

  static Property text(final String name, final String... strings) {
    return new Text(name, strings);
  }

  static Property flag(final String name) {
    return new Bytes(name);
  }

  static Property bytes(final String name, final byte... value) {
    return new Bytes(name, value);
  }

  /** 64-bit numbers, as pairs of cells. */
  static Property longs(final String name, final long... values) {
    final int[] cells = new int[2 * values.length];
    for (int i = 0; i < values.length; i++) {
      cells[2 * i] = (int) (values[i] >>> 32);
      cells[2 * i + 1] = (int) values[i];
    }
    return new Cells(name, cells);
  }
}
