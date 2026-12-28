package io.github.ghiloufibg.ymir.mmu;

/**
 * The privilege an access is made with. Supervisor mode counts twice, with and without {@code
 * mstatus.SUM}, so that toggling SUM (which Linux does around every user copy) does not flush the
 * TLB.
 */
public final class Context {
  public static final int MACHINE = 0;
  public static final int USER = 1;
  public static final int SUPERVISOR = 2;
  public static final int SUPERVISOR_USER_ACCESS = 3;
  static final int COUNT = 4;

  private Context() {}
}
