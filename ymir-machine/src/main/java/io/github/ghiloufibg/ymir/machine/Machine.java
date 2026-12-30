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
import java.util.stream.IntStream;

/**
 * The whole machine and its run loop. Everything runs on the thread that calls {@link #run}, except
 * {@link #type} and {@link #interrupt}, which any thread may call.
 */
public final class Machine implements AutoCloseable {
  /** Bounds how late console input is noticed, and the real-time timer is checked. */
  private static final long SLICE_CYCLES = 50_000;

  private final Ram ram;
  private final SystemBus bus;
  private final Turns turns;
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
    final int harts = configuration.harts();
    clint =
        new Clint(
            clock::time, lines(harts, Trap.MACHINE_SOFTWARE), lines(harts, Trap.MACHINE_TIMER));
    plic = new Plic(lines(harts, Trap.MACHINE_EXTERNAL, Trap.SUPERVISOR_EXTERNAL));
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
    turns = new Turns(createHarts(configuration));
  }

  private List<Hart> createHarts(final MachineConfiguration configuration) {
    final Hart first =
        new Hart(
            bus,
            ram,
            new AddressTranslator(ram, configuration.tlbEnabled()),
            clint::time,
            MemoryMap.RAM_BASE,
            configuration.engine());
    final List<Hart> harts = new ArrayList<>(List.of(first));
    for (int id = 1; id < configuration.harts(); id++) {
      harts.add(new Hart(first, id, new AddressTranslator(ram, configuration.tlbEnabled())));
    }
    return harts;
  }

  /** Wires for these interrupts, hart by hart. */
  private List<InterruptLine> lines(final int harts, final int... interrupts) {
    return IntStream.range(0, harts)
        .boxed()
        .flatMap(id -> IntStream.of(interrupts).mapToObj(interrupt -> line(id, interrupt)))
        .toList();
  }

  private InterruptLine line(final int id, final int interrupt) {
    return asserted -> {
      harts().get(id).control().setWired(interrupt, asserted);
      hart().requestAttention();
      if (asserted && interrupt == Trap.MACHINE_SOFTWARE && id != hart().id()) {
        turns.end(); // The sender usually waits for the receiver.
      }
    };
  }

  /** What all harts have executed together, including instructions that trapped. */
  public long cycles() {
    return turns.cycles();
  }

  /** The hart whose turn it is, and which executed the last instruction. */
  public Hart hart() {
    return turns.current();
  }

  public List<Hart> harts() {
    return turns.harts();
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
    harts().forEach(hart -> hart.transfer(state));
    turns.transfer(state);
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
      final long ticksUntilTimer = prepare();
      final Hart hart = hart();
      if (!hart.isWaiting()) {
        final long slice =
            Math.min(
                Math.min(SLICE_CYCLES, limit - cycles()),
                Math.min(clock.cyclesFor(ticksUntilTimer), turns.remaining()));
        hart.run(hart.control().cycles() + slice);
        endTurnAfterPause(hart);
      } else if (!idle(ticksUntilTimer)) {
        return StopReason.IDLE;
      }
    }
    return stopReason(finisher.request().get().kind());
  }

  /** Runs exactly one step of one hart, for debuggers and traces. */
  public Optional<StopReason> step() {
    runner = Thread.currentThread();
    if (finisher.request().isPresent()) {
      return finisher.request().map(request -> stopReason(request.kind()));
    }
    final long ticksUntilTimer = prepare();
    final Hart hart = hart();
    if (!hart.isWaiting()) {
      hart.step();
      endTurnAfterPause(hart);
    } else if (!idle(ticksUntilTimer)) {
      return Optional.of(StopReason.IDLE);
    }
    return Optional.empty();
  }

  private void endTurnAfterPause(final Hart hart) {
    if (hart.takePause()) {
      turns.end();
    }
  }

  /**
   * Lets devices act, wakes harts, and chooses the one to run. It is asleep only if all are.
   * Returns the ticks until the next timer.
   */
  private long prepare() {
    uart.update();
    final long ticksUntilTimer = clint.update();
    networkDevice.ifPresent(VirtioNetwork::update);
    final List<Hart> harts = harts();
    for (int i = 0; i < harts.size(); i++) {
      final Hart hart = harts.get(i);
      if (hart.isWaiting() && hart.control().hasPendingInterrupt()) {
        hart.resume();
      }
    }
    turns.update();
    return ticksUntilTimer;
  }

  /** Lets time pass while all harts are asleep. Returns false if nothing can ever wake them. */
  private boolean idle(final long ticksUntilTimer) {
    if (ticksUntilTimer == Long.MAX_VALUE && clock instanceof Clock.Deterministic) {
      return false;
    }
    clock.idle(ticksUntilTimer);
    return true;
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
