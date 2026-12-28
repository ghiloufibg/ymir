package io.github.ghiloufibg.ymir.devices;

import io.github.ghiloufibg.ymir.core.Device;
import io.github.ghiloufibg.ymir.core.InterruptLine;
import io.github.ghiloufibg.ymir.core.StateTransfer;
import java.util.ArrayDeque;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.IntConsumer;

/**
 * A 16550A serial port. Output is instantaneous. Input arrives in a thread-safe queue and enters
 * the 16-byte receive FIFO on the emulation thread.
 */
public final class Uart implements Device {
  private static final int FIFO_SIZE = 16;

  private static final int DATA = 0;
  private static final int INTERRUPT_ENABLE = 1;
  private static final int INTERRUPT_ID = 2;
  private static final int LINE_CONTROL = 3;
  private static final int MODEM_CONTROL = 4;
  private static final int LINE_STATUS = 5;
  private static final int MODEM_STATUS = 6;
  private static final int SCRATCH = 7;

  private static final int DIVISOR_LATCH = 0x80;
  private static final int LOOPBACK = 0x10;
  private static final int DATA_READY = 0x01;
  private static final int TRANSMITTER_EMPTY = 0x60;
  private static final int CONNECTED = 0xB0;

  private static final int RECEIVE_INTERRUPT = 1;
  private static final int TRANSMIT_INTERRUPT = 2;
  private static final int NO_INTERRUPT = 1;
  private static final int TRANSMIT_ID = 2;
  private static final int RECEIVE_ID = 4;
  private static final int FIFOS_ENABLED = 0xC0;

  private final IntConsumer output;
  private final InterruptLine interrupt;
  private final Queue<Byte> incoming = new ConcurrentLinkedQueue<>();
  private final Queue<Byte> receiveFifo = new ArrayDeque<>();

  private int interruptEnable;
  private int lineControl;
  private int modemControl;
  private int scratch;
  private int divisor;
  private boolean fifoEnabled;
  private boolean transmitInterruptPending;

  public Uart(final IntConsumer output, final InterruptLine interrupt) {
    this.output = output;
    this.interrupt = interrupt;
  }

  /** Saves or restores the registers, and the input that the guest has not read yet. */
  public void transfer(final StateTransfer state) {
    state.values(incoming);
    state.values(receiveFifo);
    interruptEnable = state.value(interruptEnable);
    lineControl = state.value(lineControl);
    modemControl = state.value(modemControl);
    scratch = state.value(scratch);
    divisor = state.value(divisor);
    fifoEnabled = state.value(fifoEnabled);
    transmitInterruptPending = state.value(transmitInterruptPending);
  }

  /** Queues a byte typed on the console. Safe to call from any thread. */
  public void receive(final byte value) {
    incoming.add(value);
  }

  public boolean hasInput() {
    return !incoming.isEmpty();
  }

  /** Moves queued input into the FIFO. The machine calls this between runs of the hart. */
  public void update() {
    if (!incoming.isEmpty() && receiveFifo.size() < FIFO_SIZE) {
      while (receiveFifo.size() < FIFO_SIZE && !incoming.isEmpty()) {
        receiveFifo.add(incoming.remove());
      }
      updateInterrupt();
    }
  }

  private void updateInterrupt() {
    interrupt.set(interruptId() != NO_INTERRUPT);
  }

  private int interruptId() {
    if ((interruptEnable & RECEIVE_INTERRUPT) != 0 && !receiveFifo.isEmpty()) {
      return RECEIVE_ID;
    }
    if ((interruptEnable & TRANSMIT_INTERRUPT) != 0 && transmitInterruptPending) {
      return TRANSMIT_ID;
    }
    return NO_INTERRUPT;
  }

  private boolean divisorSelected() {
    return (lineControl & DIVISOR_LATCH) != 0;
  }

  @Override
  public long read(final long offset, final int size) {
    return switch ((int) offset) {
      case DATA -> divisorSelected() ? divisor & 0xFF : readData();
      case INTERRUPT_ENABLE -> divisorSelected() ? divisor >>> 8 : interruptEnable;
      case INTERRUPT_ID -> readInterruptId();
      case LINE_CONTROL -> lineControl;
      case MODEM_CONTROL -> modemControl;
      case LINE_STATUS -> TRANSMITTER_EMPTY | (receiveFifo.isEmpty() ? 0 : DATA_READY);
      case MODEM_STATUS -> modemStatus();
      case SCRATCH -> scratch;
      default -> 0;
    };
  }

  private int readData() {
    final Byte value = receiveFifo.poll();
    update();
    updateInterrupt();
    return value == null ? 0 : Byte.toUnsignedInt(value);
  }

  /** Reading the identification acknowledges the transmit interrupt. */
  private int readInterruptId() {
    final int id = interruptId();
    if (id == TRANSMIT_ID) {
      transmitInterruptPending = false;
      updateInterrupt();
    }
    return id | (fifoEnabled ? FIFOS_ENABLED : 0);
  }

  /** In loopback mode, the modem outputs are wired to the modem inputs. Drivers test this. */
  private int modemStatus() {
    if ((modemControl & LOOPBACK) == 0) {
      return CONNECTED;
    }
    return (modemControl & 0x0C) << 4 | (modemControl & 0x02) << 3 | (modemControl & 0x01) << 5;
  }

  @Override
  public void write(final long offset, final int size, final long value) {
    final int data = (int) value & 0xFF;
    switch ((int) offset) {
      case DATA -> writeData(data);
      case INTERRUPT_ENABLE -> writeInterruptEnable(data);
      case INTERRUPT_ID -> writeFifoControl(data);
      case LINE_CONTROL -> lineControl = data;
      case MODEM_CONTROL -> modemControl = data & 0x1F;
      case SCRATCH -> scratch = data;
      default -> {
        // The status registers are read-only.
      }
    }
    updateInterrupt();
  }

  private void writeData(final int data) {
    if (divisorSelected()) {
      divisor = divisor & 0xFF00 | data;
    } else if ((modemControl & LOOPBACK) != 0) {
      receiveFifo.add((byte) data);
    } else {
      output.accept(data);
      transmitInterruptPending = true;
    }
  }

  private void writeInterruptEnable(final int data) {
    if (divisorSelected()) {
      divisor = divisor & 0x00FF | data << 8;
      return;
    }
    final boolean transmitNewlyEnabled = (data & ~interruptEnable & TRANSMIT_INTERRUPT) != 0;
    transmitInterruptPending |= transmitNewlyEnabled;
    interruptEnable = data & 0x0F;
  }

  private void writeFifoControl(final int data) {
    fifoEnabled = (data & 1) != 0;
    if ((data & 2) != 0) {
      receiveFifo.clear();
    }
  }
}
