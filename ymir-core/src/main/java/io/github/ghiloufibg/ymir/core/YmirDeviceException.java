package io.github.ghiloufibg.ymir.core;

/** A host-side failure behind an emulated device. */
public final class YmirDeviceException extends RuntimeException {
  private static final long serialVersionUID = 1L;

  public YmirDeviceException(final String message) {
    super(message);
  }

  public YmirDeviceException(final String message, final Throwable cause) {
    super(message, cause);
  }
}
