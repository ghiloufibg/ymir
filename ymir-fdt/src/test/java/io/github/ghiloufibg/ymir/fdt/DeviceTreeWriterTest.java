package io.github.ghiloufibg.ymir.fdt;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class DeviceTreeWriterTest {
  @Test
  void writes_the_documented_layout() {
    final Node tree =
        Node.of("", Property.cells("a", 5)).with(Node.of("cpu", Property.text("a", "x", "yz")));

    final ByteBuffer blob = ByteBuffer.wrap(DeviceTreeWriter.write(tree));

    assertThat(blob.getInt(0)).isEqualTo(0xD00D_FEED);
    assertThat(blob.getInt(4)).isEqualTo(blob.capacity());
    final int structure = blob.getInt(8);
    final int[] expected = {
      1,
      0, // Root node with an empty name.
      3,
      4,
      0,
      5, // Property "a" = <5>
      1,
      0x6370_7500, // Node "cpu"
      3,
      5,
      0,
      0x7800_797A,
      0, // Property "a" = "x", "yz", padded to 8 bytes.
      2,
      2,
      9
    };
    for (int i = 0; i < expected.length; i++) {
      assertThat(blob.getInt(structure + 4 * i)).as("cell %d", i).isEqualTo(expected[i]);
    }
    assertThat(blob.getInt(36)).isEqualTo(4 * expected.length);
    final int strings = blob.getInt(12);
    assertThat(new String(blob.array(), strings, 2, StandardCharsets.US_ASCII)).isEqualTo("a\0");
    assertThat(blob.capacity()).isEqualTo(strings + 2);
  }

  @Test
  void encodes_64_bit_values_as_two_cells() {
    assertThat(Property.longs("reg", 0x1_0000_0002L).value())
        .containsExactly(0, 0, 0, 1, 0, 0, 0, 2);
  }

  @Test
  void a_flag_has_no_value() {
    assertThat(Property.flag("ranges").value()).isEmpty();
  }
}
