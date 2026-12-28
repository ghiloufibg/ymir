package io.github.ghiloufibg.ymir.fdt;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Writes a device tree in the flattened binary format (Devicetree specification, chapter 5): a
 * header, an empty memory reservation block, the structure block and the strings block.
 */
public final class DeviceTreeWriter {
  private static final int MAGIC = 0xD00D_FEED;
  private static final int VERSION = 17;
  private static final int LAST_COMPATIBLE_VERSION = 16;
  private static final int HEADER_SIZE = 40;
  private static final int RESERVATIONS_SIZE = 16;
  private static final int BEGIN_NODE = 1;
  private static final int END_NODE = 2;
  private static final int PROPERTY = 3;
  private static final int END = 9;

  private final ByteArrayOutputStream structure = new ByteArrayOutputStream();
  private final ByteArrayOutputStream strings = new ByteArrayOutputStream();
  private final Map<String, Integer> stringOffsets = new LinkedHashMap<>();

  private DeviceTreeWriter() {}

  public static byte[] write(final Node root) {
    final DeviceTreeWriter writer = new DeviceTreeWriter();
    writer.writeNode(root);
    writer.writeCell(END);
    return writer.assemble();
  }

  private void writeNode(final Node node) {
    writeCell(BEGIN_NODE);
    writePadded(terminated(node.name()));
    for (final Property property : node.properties()) {
      final byte[] value = property.value();
      writeCell(PROPERTY);
      writeCell(value.length);
      writeCell(stringOffsets.computeIfAbsent(property.name(), this::addString));
      writePadded(value);
    }
    node.children().forEach(this::writeNode);
    writeCell(END_NODE);
  }

  private int addString(final String name) {
    final int offset = strings.size();
    strings.writeBytes(terminated(name));
    return offset;
  }

  private static byte[] terminated(final String text) {
    return (text + '\0').getBytes(StandardCharsets.US_ASCII);
  }

  private void writeCell(final int value) {
    structure.writeBytes(ByteBuffer.allocate(4).putInt(value).array());
  }

  private void writePadded(final byte[] bytes) {
    structure.writeBytes(bytes);
    structure.writeBytes(new byte[-bytes.length & 3]);
  }

  private byte[] assemble() {
    final int structureOffset = HEADER_SIZE + RESERVATIONS_SIZE;
    final int stringsOffset = structureOffset + structure.size();
    final int totalSize = stringsOffset + strings.size();
    return ByteBuffer.allocate(totalSize)
        .putInt(MAGIC)
        .putInt(totalSize)
        .putInt(structureOffset)
        .putInt(stringsOffset)
        .putInt(HEADER_SIZE)
        .putInt(VERSION)
        .putInt(LAST_COMPATIBLE_VERSION)
        .putInt(0) // Boot hart.
        .putInt(strings.size())
        .putInt(structure.size())
        .putLong(0) // The reservation block is only its terminator.
        .putLong(0)
        .put(structure.toByteArray())
        .put(strings.toByteArray())
        .array();
  }
}
