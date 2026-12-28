package io.github.ghiloufibg.ymir.machine;

/** What makes guest time advance. */
public enum ClockMode {
  /** Executed instructions: every run is identical. */
  DETERMINISTIC,
  /** The host's clock. */
  REAL_TIME
}
