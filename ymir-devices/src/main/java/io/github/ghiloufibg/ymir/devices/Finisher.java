package io.github.ghiloufibg.ymir.devices;

import io.github.ghiloufibg.ymir.core.Device;
import java.util.Optional;

/** QEMU's test finisher, through which the guest stops or resets the machine. */
public final class Finisher implements Device {
  /** Why the guest stopped. The code is only meaningful for a failure. */
  public record Request(Kind kind, int code) {}

  public enum Kind {
    POWER_OFF,
    RESET,
    FAILURE
  }

  private static final int FAIL = 0x3333;
  private static final int PASS = 0x5555;
  private static final int RESET = 0x7777;

  private Request request;

  public Optional<Request> request() {
    return Optional.ofNullable(request);
  }

  @Override
  public long read(final long offset, final int size) {
    return 0;
  }

  @Override
  public void write(final long offset, final int size, final long value) {
    if (offset != 0) {
      return;
    }
    final int code = (int) (value >>> 16) & 0xFFFF;
    switch ((int) value & 0xFFFF) {
      case PASS -> request = new Request(Kind.POWER_OFF, 0);
      case RESET -> request = new Request(Kind.RESET, 0);
      case FAIL -> request = new Request(Kind.FAILURE, code);
      default -> {
        // Not a command.
      }
    }
  }
}
