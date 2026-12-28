package io.github.ghiloufibg.ymir.devices;

/** Accesses to a part of a 64-bit register. */
final class RegisterAccess {
  private RegisterAccess() {}

  static long extract(final long register, final long offset, final int size) {
    return register >>> shift(offset) & mask(size);
  }

  static long insert(final long register, final long offset, final int size, final long value) {
    final long mask = mask(size) << shift(offset);
    return register & ~mask | value << shift(offset) & mask;
  }

  private static int shift(final long offset) {
    return (int) (offset & 7) * 8;
  }

  private static long mask(final int size) {
    return -1L >>> (64 - 8 * size);
  }
}
