package io.github.ghiloufibg.ymir.machine;

import io.github.ghiloufibg.ymir.core.MemoryMap;
import io.github.ghiloufibg.ymir.core.YmirImageException;
import io.github.ghiloufibg.ymir.cpu.Hart;
import io.github.ghiloufibg.ymir.fdt.DeviceTreeWriter;
import io.github.ghiloufibg.ymir.memory.Ram;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;

/**
 * Places the images in RAM and starts the firmware as QEMU does.
 *
 * <pre>
 * start of RAM   firmware
 * + 2 MiB        kernel
 * ...            initial RAM disk
 * end - 2 MiB    device tree, then the firmware's boot information
 * </pre>
 */
public final class BootLoader {
  private static final long MEGAPAGE = 2L << 20;
  private static final long BOOT_INFORMATION_OFFSET = 1L << 20;
  private static final int HART_REGISTER = 10; // a0
  private static final int DEVICE_TREE_REGISTER = 11; // a1
  private static final int BOOT_INFORMATION_REGISTER = 12; // a2

  /** Constants of OpenSBI's fw_dynamic.h. */
  private static final long INFORMATION_MAGIC = 0x4942_534F;

  private static final long INFORMATION_VERSION = 2;
  private static final long SUPERVISOR_MODE = 1;

  private BootLoader() {}

  public static void load(
      final Machine machine, final MachineConfiguration configuration, final BootImages images) {
    final Ram ram = machine.ram();
    final long kernelAddress = MemoryMap.RAM_BASE + MEGAPAGE;
    final long treeAddress = ram.base() + ram.size() - MEGAPAGE;

    place(ram, images.firmware(), "Firmware", MemoryMap.RAM_BASE, kernelAddress);
    final long kernelEnd = place(ram, images.kernel(), "Kernel", kernelAddress, treeAddress);
    final MachineTree.Range initrd =
        images.initrd().map(path -> placeInitrd(ram, path, kernelEnd, treeAddress)).orElse(null);

    final byte[] tree =
        DeviceTreeWriter.write(
            MachineTree.build(
                ram.size(),
                machine.harts().size(),
                machine.hasDisk(),
                machine.hasNetwork(),
                images.commandLine(),
                initrd,
                seed(configuration.clockMode())));
    ram.writeBytes(treeAddress, ByteBuffer.wrap(tree));

    final long informationAddress = treeAddress + BOOT_INFORMATION_OFFSET;
    final long[] information = {
      INFORMATION_MAGIC, INFORMATION_VERSION, kernelAddress, SUPERVISOR_MODE, 0, 0
    };
    for (int i = 0; i < information.length; i++) {
      ram.write(informationAddress + 8L * i, 8, information[i]);
    }

    // All of them start, and the firmware lets one go on.
    for (final Hart hart : machine.harts()) {
      hart.setPc(MemoryMap.RAM_BASE);
      hart.setRegister(HART_REGISTER, hart.id());
      hart.setRegister(DEVICE_TREE_REGISTER, treeAddress);
      hart.setRegister(BOOT_INFORMATION_REGISTER, informationAddress);
    }
  }

  private static byte[] seed(final ClockMode mode) {
    final byte[] seed = new byte[32];
    if (mode == ClockMode.REAL_TIME) {
      new SecureRandom().nextBytes(seed);
    } else {
      seed[0] = 1; // Any constant will do: runs must be identical.
    }
    return seed;
  }

  private static MachineTree.Range placeInitrd(
      final Ram ram, final Path path, final long kernelEnd, final long limit) {
    final byte[] content = read(path, "Initial RAM disk");
    final long address = limit - content.length & ~(MEGAPAGE - 1);
    // The kernel uses memory after its own image before it reads the RAM disk.
    if (address < kernelEnd + 4 * MEGAPAGE) {
      throw tooLarge("Initial RAM disk", path);
    }
    ram.writeBytes(address, ByteBuffer.wrap(content));
    return new MachineTree.Range(address, address + content.length);
  }

  private static long place(
      final Ram ram, final Path path, final String what, final long address, final long limit) {
    final byte[] content = read(path, what);
    if (content.length > limit - address) {
      throw tooLarge(what, path);
    }
    ram.writeBytes(address, ByteBuffer.wrap(content));
    return address + content.length;
  }

  private static byte[] read(final Path path, final String what) {
    if (!Files.isRegularFile(path)) {
      throw new YmirImageException(what + " not found: " + path);
    }
    try {
      final byte[] content = Files.readAllBytes(path);
      if (content.length == 0) {
        throw new YmirImageException(what + " is empty: " + path);
      }
      return content;
    } catch (final IOException e) {
      throw new YmirImageException("Cannot read " + path, e);
    }
  }

  private static YmirImageException tooLarge(final String what, final Path path) {
    return new YmirImageException(what + " does not fit in the memory of the machine: " + path);
  }
}
