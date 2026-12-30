package io.github.ghiloufibg.ymir.machine;

import io.github.ghiloufibg.ymir.core.InterruptLine;
import io.github.ghiloufibg.ymir.core.MemoryMap;
import io.github.ghiloufibg.ymir.core.StateTransfer;
import io.github.ghiloufibg.ymir.cpu.Hart;
import io.github.ghiloufibg.ymir.cpu.Trap;
import io.github.ghiloufibg.ymir.devices.BlockStorage;
import io.github.ghiloufibg.ymir.devices.Clint;
import io.github.ghiloufibg.ymir.devices.Finisher;
import io.github.ghiloufibg.ymir.devices.NetworkLink;
import io.github.ghiloufibg.ymir.devices.Plic;
import io.github.ghiloufibg.ymir.devices.Uart;
import io.github.ghiloufibg.ymir.devices.VirtioBlock;
import io.github.ghiloufibg.ymir.devices.VirtioNetwork;
import io.github.ghiloufibg.ymir.memory.Ram;
import io.github.ghiloufibg.ymir.memory.SystemBus;
import io.github.ghiloufibg.ymir.memory.SystemBus.Mapping;
import io.github.ghiloufibg.ymir.mmu.AddressTranslator;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.locks.LockSupport;
import java.util.function.IntConsumer;

/**
 * The whole machine and its run loop. Everything runs on the thread that calls {@link #run}, except
 * {@link #type} and {@link #interrupt}, which any thread may call.
 */
public final class Machine implements AutoCloseable {
  /** Bounds how late console input is noticed, and the real-time timer is checked. */
  private static final long SLICE_CYCLES = 50_000;

  private final Ram ram;
  private final SystemBus bus;
  private final Hart hart;
  private final Clock clock;
  private final Clint clint;
  private final Uart uart;
  private final Plic plic;
  private final ClockMode clockMode;
  private final Optional<BlockStorage> disk;
  private final Optional<VirtioBlock> diskDevice;
  private final Optional<NetworkLink> network;
  private final Optional<VirtioNetwork> networkDevice;
  private final Finisher finisher = new Finisher();
  private volatile Thread runner;
  private volatile boolean interrupted;

  /**
   * @param console receives the bytes the guest prints
   * @param disk the caller keeps ownership of it
   */
  public Machine(
      final MachineConfiguration configuration,
      final IntConsumer console,
      final Optional<BlockStorage> disk) {
    this(configuration, console, disk, Optional.empty());
  }

  /**
   * @param console receives the bytes the guest prints
   * @param disk the caller keeps ownership of it
   * @param network closed together with the machine
   */
  public Machine(
      final MachineConfiguration configuration,
      final IntConsumer console,
      final Optional<BlockStorage> disk,
      final Optional<NetworkLink> network) {
    this.disk = disk;
    this.network = network;
    clockMode = configuration.clockMode();
    ram = new Ram(MemoryMap.RAM_BASE, configuration.ramSize());
    clock = Clock.of(configuration.clockMode(), this::cycles);
    clint = new Clint(clock::time, hartLine(Trap.MACHINE_SOFTWARE), hartLine(Trap.MACHINE_TIMER));
    plic = new Plic(List.of(hartLine(Trap.MACHINE_EXTERNAL), hartLine(Trap.SUPERVISOR_EXTERNAL)));
    uart = new Uart(console, plic.source(MemoryMap.UART_IRQ));

    final List<Mapping> mappings = new ArrayList<>();
    mappings.add(
        new Mapping("finisher", MemoryMap.FINISHER_BASE, MemoryMap.FINISHER_SIZE, finisher));
    mappings.add(new Mapping("clint", MemoryMap.CLINT_BASE, MemoryMap.CLINT_SIZE, clint));
    mappings.add(new Mapping("plic", MemoryMap.PLIC_BASE, MemoryMap.PLIC_SIZE, plic));
    mappings.add(new Mapping("uart", MemoryMap.UART_BASE, MemoryMap.UART_SIZE, uart));
    diskDevice =
        disk.map(storage -> new VirtioBlock(storage, ram, plic.source(MemoryMap.DISK_IRQ)));
    diskDevice
        .map(device -> new Mapping("disk", MemoryMap.DISK_BASE, MemoryMap.VIRTIO_SIZE, device))
        .ifPresent(mappings::add);
    networkDevice =
        network.map(link -> new VirtioNetwork(link, ram, plic.source(MemoryMap.NETWORK_IRQ)));
    networkDevice
        .map(
            device -> new Mapping("network", MemoryMap.NETWORK_BASE, MemoryMap.VIRTIO_SIZE, device))
        .ifPresent(mappings::add);
    network.ifPresent(link -> link.onArrival(() -> LockSupport.unpark(runner)));
    bus = new SystemBus(ram, mappings);
    hart =
        new Hart(
            bus,
            ram,
            new AddressTranslator(ram, configuration.tlbEnabled()),
            clint::time,
            MemoryMap.RAM_BASE,
            configuration.engine());
  }

  private InterruptLine hartLine(final int interrupt) {
    return asserted -> {
      hart().control().setWired(interrupt, asserted);
      hart().requestAttention();
    };
  }

  private long cycles() {
    return hart.control().cycles();
  }

  public Hart hart() {
    return hart;
  }

  public Ram ram() {
    return ram;
  }

  public SystemBus bus() {
    return bus;
  }

  boolean hasDisk() {
    return disk.isPresent();
  }

  Optional<BlockStorage> disk() {
    return disk;
  }

  boolean hasNetwork() {
    return network.isPresent();
  }

  ClockMode clockMode() {
    return clockMode;
  }

  boolean isStopped() {
    return finisher.request().isPresent();
  }

  /** Saves or restores everything except the content of RAM and of the disk. */
  void transfer(final StateTransfer state) {
    hart.transfer(state);
    clock.transfer(state);
    clint.transfer(state);
    plic.transfer(state);
    uart.transfer(state);
    diskDevice.ifPresent(device -> device.transfer(state));
    networkDevice.ifPresent(device -> device.transfer(state));
  }

  /** The failure code, once {@link #run} has returned {@link StopReason#FAILURE}. */
  public int failureCode() {
    return finisher.request().map(Finisher.Request::code).orElse(0);
  }

  /** Types a byte on the console. */
  public void type(final byte value) {
    uart.receive(value);
    LockSupport.unpark(runner);
  }

  /** Makes {@link #run} return soon, even if the guest is asleep. Any thread may call this. */
  public void interrupt() {
    interrupted = true;
    LockSupport.unpark(runner);
  }

  /** Runs until the guest stops, or has executed this many more cycles. */
  public StopReason run(final long maxCycles) {
    runner = Thread.currentThread();
    final long limit = saturatedAdd(cycles(), maxCycles);
    while (finisher.request().isEmpty()) {
      if (interrupted) {
        interrupted = false;
        return StopReason.INTERRUPTED;
      }
      if (cycles() >= limit) {
        return StopReason.CYCLE_LIMIT;
      }
      if (!prepare()) {
        return StopReason.IDLE;
      }
      if (!hart.isWaiting()) {
        final long untilTimer = clock.cyclesFor(clint.ticksUntilTimer());
        final long slice = untilTimer <= 0 ? SLICE_CYCLES : Math.min(untilTimer, SLICE_CYCLES);
        hart.run(Math.min(limit, cycles() + slice));
      }
    }
    return stopReason(finisher.request().get().kind());
  }

  /** Runs exactly one step of the hart, for debuggers and traces. */
  public Optional<StopReason> step() {
    runner = Thread.currentThread();
    if (finisher.request().isPresent()) {
      return finisher.request().map(request -> stopReason(request.kind()));
    }
    if (!prepare()) {
      return Optional.of(StopReason.IDLE);
    }
    if (!hart.isWaiting()) {
      hart.step();
    }
    return Optional.empty();
  }

  /** Lets devices act, and time pass if the hart is waiting. Returns false if it is stuck. */
  private boolean prepare() {
    uart.update();
    clint.update();
    networkDevice.ifPresent(VirtioNetwork::update);
    if (!hart.isWaiting()) {
      return true;
    }
    if (hart.control().hasPendingInterrupt()) {
      hart.resume();
      return true;
    }
    final long ticks = clint.ticksUntilTimer();
    final boolean stuck = ticks == Long.MAX_VALUE && clock instanceof Clock.Deterministic;
    if (!stuck) {
      clock.idle(ticks);
    }
    return !stuck;
  }

  private static StopReason stopReason(final Finisher.Kind kind) {
    return switch (kind) {
      case POWER_OFF -> StopReason.POWER_OFF;
      case RESET -> StopReason.RESET;
      case FAILURE -> StopReason.FAILURE;
    };
  }

  private static long saturatedAdd(final long a, final long b) {
    return b > Long.MAX_VALUE - a ? Long.MAX_VALUE : a + b;
  }

  @Override
  public void close() {
    network.ifPresent(NetworkLink::close);
    ram.close();
  }
}
