package io.github.ghiloufibg.ymir.memory;

import io.github.ghiloufibg.ymir.core.Bus;
import io.github.ghiloufibg.ymir.core.Device;
import io.github.ghiloufibg.ymir.core.YmirConfigurationException;
import java.util.List;

/** Routes physical addresses to RAM or to a device. */
public final class SystemBus implements Bus {
  /** The address range of one device. */
  public record Mapping(String name, long base, long size, Device device) {
    private boolean contains(final long address, final int length) {
      final long offset = address - base;
      return offset >= 0 && offset <= size - length;
    }

    private boolean overlaps(final long otherBase, final long otherSize) {
      return base < otherBase + otherSize && otherBase < base + size;
    }
  }

  private final Ram ram;
  private final List<Mapping> mappings;

  public SystemBus(final Ram ram, final List<Mapping> mappings) {
    this.ram = ram;
    this.mappings = List.copyOf(mappings);
    for (final Mapping mapping : this.mappings) {
      requireNoOverlap(mapping);
    }
  }

  private void requireNoOverlap(final Mapping mapping) {
    final boolean overlapsDevice =
        mappings.stream()
            .anyMatch(other -> other != mapping && other.overlaps(mapping.base, mapping.size));
    if (overlapsDevice || mapping.overlaps(ram.base(), ram.size())) {
      throw new YmirConfigurationException("Overlapping memory region: " + mapping.name);
    }
  }

  private Mapping find(final long address, final int size) {
    for (final Mapping mapping : mappings) {
      if (mapping.contains(address, size)) {
        return mapping;
      }
    }
    return null;
  }

  @Override
  public boolean isAccessible(final long address, final int size) {
    return ram.contains(address, size)
        || ((address & (size - 1)) == 0 && find(address, size) != null);
  }

  @Override
  public long read(final long address, final int size) {
    if (ram.contains(address, size)) {
      return ram.read(address, size);
    }
    final Mapping mapping = find(address, size);
    return mapping.device.read(address - mapping.base, size);
  }

  @Override
  public void write(final long address, final int size, final long value) {
    if (ram.contains(address, size)) {
      ram.write(address, size, value);
      return;
    }
    final Mapping mapping = find(address, size);
    mapping.device.write(address - mapping.base, size, value);
  }
}
