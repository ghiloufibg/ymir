package io.github.ghiloufibg.ymir.cpu;

/** The memory access of the last instruction. Reused for every instruction, so never keep it. */
public final class MemoryAccess {
  private boolean loaded;
  private boolean stored;
  private long address;
  private int size;
  private long storedValue;

  void clear() {
    loaded = false;
    stored = false;
  }

  void load(final long newAddress) {
    loaded = true;
    address = newAddress;
  }

  void store(final long newAddress, final int newSize, final long value) {
    stored = true;
    address = newAddress;
    size = newSize;
    storedValue = value;
  }

  public boolean loaded() {
    return loaded;
  }

  public boolean stored() {
    return stored;
  }

  public long address() {
    return address;
  }

  public int size() {
    return size;
  }

  public long storedValue() {
    return storedValue;
  }
}
