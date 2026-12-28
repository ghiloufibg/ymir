package io.github.ghiloufibg.ymir.core;

/** A level-triggered interrupt wire. */
@FunctionalInterface
public interface InterruptLine {
  void set(boolean asserted);
}
