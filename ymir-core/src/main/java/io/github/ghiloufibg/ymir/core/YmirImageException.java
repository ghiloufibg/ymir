package io.github.ghiloufibg.ymir.core;

/** A firmware, kernel or disk image that cannot be used. */
public final class YmirImageException extends RuntimeException {
  private static final long serialVersionUID = 1L;

  public YmirImageException(final String message) {
    super(message);
  }

  public YmirImageException(final String message, final Throwable cause) {
    super(message, cause);
  }
}
