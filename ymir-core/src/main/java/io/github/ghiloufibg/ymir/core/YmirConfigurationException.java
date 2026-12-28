package io.github.ghiloufibg.ymir.core;

/** An invalid machine configuration or command line. */
public final class YmirConfigurationException extends RuntimeException {
  private static final long serialVersionUID = 1L;

  public YmirConfigurationException(final String message) {
    super(message);
  }

  public YmirConfigurationException(final String message, final Throwable cause) {
    super(message, cause);
  }
}
