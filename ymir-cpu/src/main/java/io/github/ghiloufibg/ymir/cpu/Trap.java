package io.github.ghiloufibg.ymir.cpu;

/** Exception and interrupt codes, as written to {@code mcause} and {@code scause}. */
public final class Trap {
  public static final int INSTRUCTION_ACCESS_FAULT = 1;
  public static final int ILLEGAL_INSTRUCTION = 2;
  public static final int BREAKPOINT = 3;
  public static final int LOAD_MISALIGNED = 4;
  public static final int LOAD_ACCESS_FAULT = 5;
  public static final int STORE_MISALIGNED = 6;
  public static final int STORE_ACCESS_FAULT = 7;

  /** Plus the privilege level the call was made from. */
  public static final int ENVIRONMENT_CALL = 8;

  public static final int INSTRUCTION_PAGE_FAULT = 12;
  public static final int LOAD_PAGE_FAULT = 13;
  public static final int STORE_PAGE_FAULT = 15;

  public static final int SUPERVISOR_SOFTWARE = 1;
  public static final int MACHINE_SOFTWARE = 3;
  public static final int SUPERVISOR_TIMER = 5;
  public static final int MACHINE_TIMER = 7;
  public static final int SUPERVISOR_EXTERNAL = 9;
  public static final int MACHINE_EXTERNAL = 11;

  static final int NONE = -1;

  private Trap() {}
}
