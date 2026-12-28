package io.github.ghiloufibg.ymir.mmu;

/** Kinds of memory access, as int constants because they index the TLB. */
public final class Access {
  public static final int READ = 0;
  public static final int WRITE = 1;
  public static final int EXECUTE = 2;
  static final int COUNT = 3;

  private Access() {}
}
