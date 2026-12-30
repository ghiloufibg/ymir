package io.github.ghiloufibg.ymir.core;

/** Physical addresses and interrupt numbers of the machine, as on QEMU's virt board. */
public final class MemoryMap {
  public static final long FINISHER_BASE = 0x0010_0000L;
  public static final long FINISHER_SIZE = 0x1000L;
  public static final long CLINT_BASE = 0x0200_0000L;
  public static final long CLINT_SIZE = 0x1_0000L;
  public static final long PLIC_BASE = 0x0C00_0000L;
  public static final long PLIC_SIZE = 0x60_0000L;
  public static final long UART_BASE = 0x1000_0000L;
  public static final long UART_SIZE = 0x100L;
  public static final long DISK_BASE = 0x1000_1000L;
  public static final long NETWORK_BASE = 0x1000_2000L;
  public static final long VIRTIO_SIZE = 0x1000L;
  public static final long RAM_BASE = 0x8000_0000L;

  public static final int DISK_IRQ = 1;
  public static final int NETWORK_IRQ = 2;
  public static final int UART_IRQ = 10;

  public static final long TIMEBASE_FREQUENCY = 10_000_000L;

  private MemoryMap() {}
}
