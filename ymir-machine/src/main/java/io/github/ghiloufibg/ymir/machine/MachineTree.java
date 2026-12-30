package io.github.ghiloufibg.ymir.machine;

import static io.github.ghiloufibg.ymir.fdt.Property.bytes;
import static io.github.ghiloufibg.ymir.fdt.Property.cells;
import static io.github.ghiloufibg.ymir.fdt.Property.flag;
import static io.github.ghiloufibg.ymir.fdt.Property.longs;
import static io.github.ghiloufibg.ymir.fdt.Property.text;

import io.github.ghiloufibg.ymir.core.MemoryMap;
import io.github.ghiloufibg.ymir.cpu.Trap;
import io.github.ghiloufibg.ymir.devices.Plic;
import io.github.ghiloufibg.ymir.fdt.Node;
import io.github.ghiloufibg.ymir.fdt.Property;
import java.util.ArrayList;
import java.util.List;

/** Describes the machine as a device tree, with the names and values of QEMU's virt board. */
final class MachineTree {
  private static final int CPU_INTERRUPTS = 1;
  private static final int PLIC = 2;
  private static final int FINISHER = 3;
  private static final int UART_CLOCK = 3_686_400;
  private static final int POWER_OFF_VALUE = 0x5555;
  private static final int REBOOT_VALUE = 0x7777;
  private static final String CONSOLE = "/soc/serial@10000000";

  /** The address range of the initial RAM disk. */
  record Range(long start, long end) {}

  private MachineTree() {}

  static Node build(
      final long ramSize,
      final boolean hasDisk,
      final boolean hasNetwork,
      final String commandLine,
      final Range initrd,
      final byte[] seed) {
    return Node.of(
            "",
            cells("#address-cells", 2),
            cells("#size-cells", 2),
            text("compatible", "riscv-virtio"),
            text("model", "ymir"))
        .with(
            chosen(commandLine, initrd, seed),
            Node.of(
                "memory@80000000",
                text("device_type", "memory"),
                longs("reg", MemoryMap.RAM_BASE, ramSize)),
            cpus(),
            syscon("poweroff", POWER_OFF_VALUE),
            syscon("reboot", REBOOT_VALUE),
            soc(hasDisk, hasNetwork));
  }

  private static Node chosen(final String commandLine, final Range initrd, final byte[] seed) {
    final List<Property> properties =
        new ArrayList<>(
            List.of(
                text("bootargs", commandLine),
                text("stdout-path", CONSOLE),
                bytes("rng-seed", seed)));
    if (initrd != null) {
      properties.add(longs("linux,initrd-start", initrd.start()));
      properties.add(longs("linux,initrd-end", initrd.end()));
    }
    return new Node("chosen", properties, List.of());
  }

  private static Node cpus() {
    final Node interrupts =
        Node.of(
            "interrupt-controller",
            cells("#interrupt-cells", 1),
            flag("interrupt-controller"),
            text("compatible", "riscv,cpu-intc"),
            cells("phandle", CPU_INTERRUPTS));
    final Node cpu =
        Node.of(
                "cpu@0",
                text("device_type", "cpu"),
                cells("reg", 0),
                text("status", "okay"),
                text("compatible", "riscv"),
                text("riscv,isa", "rv64imafdc_zicntr_zicsr_zifencei"),
                text("riscv,isa-base", "rv64i"),
                text(
                    "riscv,isa-extensions",
                    "i",
                    "m",
                    "a",
                    "f",
                    "d",
                    "c",
                    "zicntr",
                    "zicsr",
                    "zifencei"),
                text("mmu-type", "riscv,sv39"))
            .with(interrupts);
    return Node.of(
            "cpus",
            cells("#address-cells", 1),
            cells("#size-cells", 0),
            cells("timebase-frequency", (int) MemoryMap.TIMEBASE_FREQUENCY))
        .with(cpu);
  }

  private static Node syscon(final String action, final int value) {
    return Node.of(
        action,
        text("compatible", "syscon-" + action),
        cells("regmap", FINISHER),
        cells("offset", 0),
        cells("value", value));
  }

  private static Node soc(final boolean hasDisk, final boolean hasNetwork) {
    final Node devices =
        Node.of(
            "soc",
            cells("#address-cells", 2),
            cells("#size-cells", 2),
            text("compatible", "simple-bus"),
            flag("ranges"));
    final List<Node> children =
        new ArrayList<>(
            List.of(
                Node.of(
                    "test@100000",
                    text("compatible", "sifive,test1", "sifive,test0", "syscon"),
                    longs("reg", MemoryMap.FINISHER_BASE, MemoryMap.FINISHER_SIZE),
                    cells("phandle", FINISHER)),
                Node.of(
                    "clint@2000000",
                    text("compatible", "sifive,clint0", "riscv,clint0"),
                    longs("reg", MemoryMap.CLINT_BASE, MemoryMap.CLINT_SIZE),
                    cells(
                        "interrupts-extended",
                        CPU_INTERRUPTS,
                        Trap.MACHINE_SOFTWARE,
                        CPU_INTERRUPTS,
                        Trap.MACHINE_TIMER)),
                Node.of(
                    "plic@c000000",
                    text("compatible", "sifive,plic-1.0.0", "riscv,plic0"),
                    longs("reg", MemoryMap.PLIC_BASE, MemoryMap.PLIC_SIZE),
                    cells("#address-cells", 0),
                    cells("#interrupt-cells", 1),
                    flag("interrupt-controller"),
                    cells(
                        "interrupts-extended",
                        CPU_INTERRUPTS,
                        Trap.MACHINE_EXTERNAL,
                        CPU_INTERRUPTS,
                        Trap.SUPERVISOR_EXTERNAL),
                    cells("riscv,ndev", Plic.SOURCES),
                    cells("phandle", PLIC)),
                Node.of(
                    "serial@10000000",
                    text("compatible", "ns16550a"),
                    longs("reg", MemoryMap.UART_BASE, MemoryMap.UART_SIZE),
                    cells("clock-frequency", UART_CLOCK),
                    cells("interrupt-parent", PLIC),
                    cells("interrupts", MemoryMap.UART_IRQ))));
    if (hasDisk) {
      children.add(virtio(MemoryMap.DISK_BASE, MemoryMap.DISK_IRQ));
    }
    if (hasNetwork) {
      children.add(virtio(MemoryMap.NETWORK_BASE, MemoryMap.NETWORK_IRQ));
    }
    return new Node(devices.name(), devices.properties(), children);
  }

  private static Node virtio(final long address, final int interrupt) {
    return Node.of(
        "virtio_mmio@" + Long.toHexString(address),
        text("compatible", "virtio,mmio"),
        longs("reg", address, MemoryMap.VIRTIO_SIZE),
        cells("interrupt-parent", PLIC),
        cells("interrupts", interrupt));
  }
}
