package io.github.ghiloufibg.ymir.memory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.ghiloufibg.ymir.core.Device;
import io.github.ghiloufibg.ymir.core.YmirConfigurationException;
import io.github.ghiloufibg.ymir.memory.SystemBus.Mapping;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class SystemBusTest {
  private static final long BASE = 0x8000_0000L;

  private static final Device ECHO =
      new Device() {
        @Override
        public long read(final long offset, final int size) {
          return offset;
        }

        @Override
        public void write(final long offset, final int size, final long value) {}
      };

  private final Ram ram = new Ram(BASE, 8192);
  private final SystemBus bus =
      new SystemBus(ram, List.of(new Mapping("echo", 0x1000, 0x100, ECHO)));

  @AfterEach
  void closeRam() {
    ram.close();
  }

  @Test
  void memory_is_little_endian_and_zero_extended() {
    bus.write(BASE + 1, 8, 0x8877_6655_4433_2211L);

    assertThat(bus.read(BASE + 1, 1)).isEqualTo(0x11);
    assertThat(bus.read(BASE + 7, 2)).isEqualTo(0x8877);
    assertThat(bus.read(BASE + 5, 4)).isEqualTo(0x8877_6655L);
    assertThat(bus.read(BASE + 1, 8)).isEqualTo(0x8877_6655_4433_2211L);
  }

  @Test
  void devices_see_offsets() {
    assertThat(bus.read(0x1008, 4)).isEqualTo(8);
  }

  @Test
  void rejects_unmapped_addresses_and_region_ends() {
    assertThat(bus.isAccessible(0, 4)).isFalse();
    assertThat(bus.isAccessible(-1, 1)).isFalse();
    assertThat(bus.isAccessible(0x10FC, 4)).isTrue();
    assertThat(bus.isAccessible(0x10FC, 8)).isFalse();
    assertThat(bus.isAccessible(BASE + 8188, 4)).isTrue();
    assertThat(bus.isAccessible(BASE + 8188, 8)).isFalse();
  }

  @Test
  void only_ram_accepts_misaligned_accesses() {
    assertThat(bus.isAccessible(BASE + 1, 4)).isTrue();
    assertThat(bus.isAccessible(0x1001, 4)).isFalse();
  }

  @Test
  void rejects_overlapping_regions() {
    final List<Mapping> overlapping =
        List.of(new Mapping("a", 0x1000, 0x100, ECHO), new Mapping("b", 0x10FF, 0x100, ECHO));

    assertThatThrownBy(() -> new SystemBus(ram, overlapping))
        .isInstanceOf(YmirConfigurationException.class)
        .hasMessageContaining("Overlapping memory region: a");
  }

  @Test
  void rejects_an_invalid_ram_size() {
    assertThatThrownBy(() -> new Ram(BASE, 1000)).isInstanceOf(YmirConfigurationException.class);
  }
}
