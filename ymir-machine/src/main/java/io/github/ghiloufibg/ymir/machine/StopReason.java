package io.github.ghiloufibg.ymir.machine;

/** Why {@link Machine#run} returned. */
public enum StopReason {
  POWER_OFF,
  RESET,
  /** The guest reported a failure through the finisher. */
  FAILURE,
  CYCLE_LIMIT,
  /** The hart waits for an interrupt that nothing can cause any more, except new input. */
  IDLE
}
