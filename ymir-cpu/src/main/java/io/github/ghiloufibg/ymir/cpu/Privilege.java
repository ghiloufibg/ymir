package io.github.ghiloufibg.ymir.cpu;

/** Privilege levels with their architectural encoding. */
public final class Privilege {
  public static final int USER = 0;
  public static final int SUPERVISOR = 1;
  public static final int MACHINE = 3;

  private Privilege() {}
}
