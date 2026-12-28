package io.github.ghiloufibg.ymir.core;

/**
 * The physical address space. Callers check {@link #isAccessible} first: an inaccessible address is
 * a guest fault, which the caller turns into a RISC-V trap.
 */
public interface Bus {
  boolean isAccessible(long address, int size);

  long read(long address, int size);

  void write(long address, int size, long value);
}
