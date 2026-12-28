package io.github.ghiloufibg.ymir.core;

/** A malformed or unsupported ELF file. */
public final class YmirElfException extends RuntimeException {
  private static final long serialVersionUID = 1L;

  public YmirElfException(final String message) {
    super(message);
  }

  public YmirElfException(final String message, final Throwable cause) {
    super(message, cause);
  }
}
