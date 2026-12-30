package io.github.ghiloufibg.ymir.network;

import java.io.IOException;
import java.net.StandardSocketOptions;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.SocketChannel;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;

/**
 * One connection of the guest: TCP towards the guest (RFC 9293), and a socket of the host on the
 * other side. The guest's opening is only accepted once the host's socket is connected, so a
 * refused connection looks refused to the guest.
 *
 * <p>The network to the guest is short and its frames stay in order. So data ahead of a gap is not
 * kept but sent again, and there is no congestion control.
 */
final class TcpConnection {
  private static final int BUFFER_SIZE = 0xFFFF; // The largest window without scaling.
  private static final int LARGEST_SEGMENT = Ipv4Packet.LARGEST_PAYLOAD - 20;
  private static final int DEFAULT_SEGMENT = 536;
  private static final int SMALLEST_SEGMENT = 64;
  private static final int MOST_EARLY = 64;
  private static final int DUPLICATES_OF_A_LOSS = 3;
  private static final long FIRST_TIMEOUT_NANOS = 300_000_000L;
  private static final long LONGEST_TIMEOUT_NANOS = 10_000_000_000L;
  private static final int MOST_TIMEOUTS = 12;

  private enum State {
    CONNECTING,
    ACCEPTING,
    OPEN,
    CLOSED
  }

  private final SocketChannel channel;
  private final SelectionKey key;
  private final int guestPort;
  private final int port;
  private final Consumer<TcpSegment> output;
  private State state = State.CONNECTING;

  private final ByteBuffer toHost = ByteBuffer.allocate(BUFFER_SIZE);
  private int expected; // The next sequence number of the guest.
  private int windowEnd; // How far the guest may send, as far as it knows.
  private boolean guestFinished;
  private boolean hostOutputClosed;
  private boolean acknowledgmentDue;

  /** What came after a gap, by sequence number. Kept until the gap is filled. */
  private final Map<Integer, TcpSegment> early = new HashMap<>();

  private final byte[] toGuest = new byte[BUFFER_SIZE];
  private int buffered; // Bytes in toGuest, the first of which is unacknowledged.
  private int unacknowledged;
  private int next; // The sequence number to send next. Goes back after a loss.
  private int highest; // The end of everything ever sent.
  private boolean hostFinished;
  private boolean endAcknowledged;
  private int guestWindow;
  private final int segmentSize;
  private int duplicates;

  private boolean timerRunning;
  private long deadline;
  private int timeouts;

  /**
   * @param key of the channel, which is connecting
   * @param opening the guest's first segment
   */
  TcpConnection(
      final SocketChannel channel,
      final SelectionKey key,
      final TcpSegment opening,
      final int initialSequence,
      final Consumer<TcpSegment> output) {
    this.channel = channel;
    this.key = key;
    this.guestPort = opening.sourcePort();
    this.port = opening.destinationPort();
    this.output = output;
    this.expected = opening.sequence() + 1;
    this.guestWindow = opening.window();
    this.unacknowledged = initialSequence;
    this.next = initialSequence;
    this.highest = initialSequence;
    final int offered = opening.largestSegment() == 0 ? DEFAULT_SEGMENT : opening.largestSegment();
    this.segmentSize = Math.clamp(offered, SMALLEST_SEGMENT, LARGEST_SEGMENT);
  }

  boolean isClosed() {
    return state == State.CLOSED;
  }

  /** Handles a segment of the guest. */
  void receive(final TcpSegment segment) {
    if (segment.has(TcpSegment.RST)) {
      if (segment.sequence() == expected || state == State.OPEN && isInWindow(segment)) {
        close();
      }
      return;
    }
    if (state == State.CONNECTING) {
      return; // The guest repeats itself, since the host's network is slow.
    }
    if (segment.has(TcpSegment.SYN)) {
      if (state == State.ACCEPTING) {
        accept();
      } else {
        acknowledgmentDue = true;
      }
      return;
    }
    if (!segment.has(TcpSegment.ACK) || !acknowledge(segment)) {
      return;
    }
    if (segment.length() > 0 || segment.sequence() != expected) {
      acknowledgmentDue = true;
      takeData(segment);
    }
    transmit();
  }

  private boolean isInWindow(final TcpSegment segment) {
    final int offset = segment.sequence() - expected;
    return offset >= 0 && offset < windowEnd - expected;
  }

  /** Returns false if the segment is to be ignored. */
  private boolean acknowledge(final TcpSegment segment) {
    final int progress = segment.acknowledgment() - unacknowledged;
    if (segment.acknowledgment() - highest > 0) {
      acknowledgmentDue = true;
      return false;
    }
    if (progress < 0) {
      return true;
    }
    if (state == State.ACCEPTING) {
      if (progress == 0) {
        return false;
      }
      state = State.OPEN;
      unacknowledged++;
      next = unacknowledged;
    }
    if (progress > 0) {
      final int advance = segment.acknowledgment() - unacknowledged;
      final int bytes = Math.min(advance, buffered);
      endAcknowledged = advance > buffered;
      System.arraycopy(toGuest, bytes, toGuest, 0, buffered - bytes);
      buffered -= bytes;
      unacknowledged = segment.acknowledgment();
      if (next - unacknowledged < 0) {
        next = unacknowledged;
      }
      duplicates = 0;
      timerRunning = false;
    } else if (next != unacknowledged && segment.length() == 0 && segment.window() == guestWindow) {
      duplicates++;
      if (duplicates == DUPLICATES_OF_A_LOSS) {
        next = unacknowledged;
      }
    }
    timeouts = 0; // Whatever it says, the guest is there.
    guestWindow = segment.window();
    return true;
  }

  private void takeData(final TcpSegment segment) {
    if (segment.sequence() - expected > 0) {
      if (segment.length() > 0 && isInWindow(segment) && early.size() < MOST_EARLY) {
        early.put(segment.sequence(), segment);
      }
      sendAcknowledgment(); // One for each segment after a gap (RFC 5681, section 3.2).
      return;
    }
    append(segment);
    for (TcpSegment next = removeUsable(); next != null; next = removeUsable()) {
      append(next);
    }
    writeToHost();
  }

  /** An early segment that no longer comes after a gap, or null. */
  private TcpSegment removeUsable() {
    for (final Integer sequence : early.keySet()) {
      if (sequence - expected <= 0) {
        return early.remove(sequence);
      }
    }
    return null;
  }

  private void append(final TcpSegment segment) {
    final int known = expected - segment.sequence();
    final ByteBuffer data = segment.data();
    if (known > data.remaining() || guestFinished) {
      return; // Nothing new.
    }
    final ByteBuffer fresh = data.slice(known, data.remaining() - known);
    final int accepted = Math.min(fresh.remaining(), toHost.remaining());
    toHost.put(fresh.slice(0, accepted));
    expected += accepted;
    if (accepted == fresh.remaining() && segment.has(TcpSegment.FIN)) {
      expected++;
      guestFinished = true;
    }
  }

  /** Continues when the host's socket can. */
  void ready() {
    if (!key.isValid()) {
      return;
    }
    if (key.isConnectable()) {
      connected();
    } else {
      if (key.isWritable()) {
        writeToHost();
      }
      if (state == State.OPEN && key.isReadable()) {
        readFromHost();
        transmit();
      }
    }
  }

  private void connected() {
    try {
      channel.finishConnect();
      state = State.ACCEPTING;
      highest = unacknowledged + 1;
      accept();
    } catch (final IOException e) {
      abort();
    }
  }

  private void accept() {
    acknowledgmentDue = false;
    final int flags = TcpSegment.SYN | TcpSegment.ACK;
    send(flags, unacknowledged, LARGEST_SEGMENT, ByteBuffer.allocate(0));
    startTimer();
  }

  private void writeToHost() {
    try {
      toHost.flip();
      channel.write(toHost);
      toHost.compact();
      if (toHost.position() == 0 && guestFinished && !hostOutputClosed) {
        channel.shutdownOutput();
        hostOutputClosed = true;
      }
    } catch (final IOException e) {
      abort();
      return;
    }
    final int growth = expected + toHost.remaining() - windowEnd;
    if (growth >= BUFFER_SIZE / 2) {
      acknowledgmentDue = true; // The guest may be waiting for a larger window.
    }
  }

  private void readFromHost() {
    try {
      final int count = channel.read(ByteBuffer.wrap(toGuest, buffered, BUFFER_SIZE - buffered));
      if (count < 0) {
        hostFinished = true;
      } else {
        buffered += count;
      }
    } catch (final IOException e) {
      abort();
    }
  }

  /** Sends what the guest has room for. */
  private void transmit() {
    if (state != State.OPEN || endAcknowledged) {
      return;
    }
    boolean more = true;
    while (more) {
      final int offset = next - unacknowledged;
      final int waiting = buffered - offset; // -1 once the end has been sent too.
      final int room = Math.max(0, guestWindow - offset);
      final int size = Math.min(Math.max(0, waiting), Math.min(room, segmentSize));
      final boolean last = hostFinished && size == waiting;
      final boolean worthwhile = size == segmentSize || size == waiting || offset == 0;
      more = last || size > 0 && worthwhile;
      if (more) {
        final int flags =
            TcpSegment.ACK | (size == waiting ? TcpSegment.PSH : 0) | (last ? TcpSegment.FIN : 0);
        send(flags, next, 0, ByteBuffer.wrap(toGuest, offset, size).slice());
        next += size + (last ? 1 : 0);
        if (next - highest > 0) {
          highest = next;
        }
      }
    }
    if (isWaitingForGuest() && !timerRunning) {
      startTimer();
    }
  }

  /** Something is unacknowledged, or cannot be sent because the guest's window is closed. */
  private boolean isWaitingForGuest() {
    return state == State.ACCEPTING || next != unacknowledged || buffered > 0;
  }

  private void startTimer() {
    timerRunning = true;
    final long timeout = FIRST_TIMEOUT_NANOS << Math.min(timeouts, 6);
    deadline = System.nanoTime() + Math.min(timeout, LONGEST_TIMEOUT_NANOS);
  }

  /** Nanoseconds until {@link #checkTimer} has something to do. */
  long untilTimeout() {
    return timerRunning ? Math.max(0, deadline - System.nanoTime()) : Long.MAX_VALUE;
  }

  /** Repeats what may have been lost. */
  void checkTimer() {
    if (!timerRunning || deadline - System.nanoTime() > 0) {
      return;
    }
    timerRunning = false;
    if (!isWaitingForGuest()) {
      return;
    }
    timeouts++;
    if (timeouts > MOST_TIMEOUTS) {
      abort();
    } else if (state == State.ACCEPTING) {
      accept();
    } else {
      next = unacknowledged;
      if (guestWindow == 0 && buffered > 0) {
        // One byte makes the guest say whether it has room again (section 3.8.6.1).
        send(TcpSegment.ACK, next, 0, ByteBuffer.wrap(toGuest, 0, 1).slice());
        if (highest == unacknowledged) {
          highest++;
        }
        startTimer();
      } else {
        transmit();
      }
    }
  }

  private void sendAcknowledgment() {
    // The guest ignores a segment before what it has, or beyond a closed window.
    final int sequence = guestWindow == 0 ? unacknowledged : highest;
    send(TcpSegment.ACK, sequence, 0, ByteBuffer.allocate(0));
  }

  /** Ends a round of work: acknowledges what has arrived, and chooses what to wait for. */
  void settle() {
    if (state == State.CLOSED) {
      return;
    }
    if (acknowledgmentDue) {
      sendAcknowledgment();
    }
    if (hostOutputClosed && endAcknowledged) {
      close();
      return;
    }
    int operations = 0;
    if (state == State.CONNECTING) {
      operations = SelectionKey.OP_CONNECT;
    } else if (state == State.OPEN) {
      final boolean canRead = !hostFinished && buffered < BUFFER_SIZE;
      operations =
          (canRead ? SelectionKey.OP_READ : 0)
              | (toHost.position() > 0 ? SelectionKey.OP_WRITE : 0);
    }
    if (key.isValid()) {
      key.interestOps(operations);
    }
  }

  private void send(
      final int flags, final int sequence, final int largestSegment, final ByteBuffer data) {
    acknowledgmentDue = false;
    final int window = toHost.remaining();
    windowEnd = expected + window;
    output.accept(
        new TcpSegment(port, guestPort, sequence, expected, flags, window, largestSegment, data));
  }

  /** Tells the guest that the connection is broken. */
  void abort() {
    if (state != State.CLOSED) {
      send(TcpSegment.RST | TcpSegment.ACK, highest, 0, ByteBuffer.allocate(0));
      close();
    }
  }

  /** Unless both sides had finished, the host's peer sees a broken connection too. */
  void close() {
    if (state == State.CLOSED) {
      return;
    }
    final boolean complete = hostOutputClosed && hostFinished;
    state = State.CLOSED;
    timerRunning = false;
    try {
      if (!complete && channel.isConnected()) {
        channel.setOption(StandardSocketOptions.SO_LINGER, 0);
      }
    } catch (final IOException e) {
      // The connection is gone already.
    }
    Channels.closeQuietly(channel);
  }
}
