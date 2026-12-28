package io.github.ghiloufibg.ymir.cpu;

import io.github.ghiloufibg.ymir.memory.Ram;
import java.lang.constant.ClassDesc;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandles;
import java.util.Optional;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Finds the code that runs often, and compiles it on another thread. That thread gets a copy of the
 * page, so that only the emulation thread ever touches the state of the machine.
 *
 * <p>When compiled code becomes available depends on the host, but this changes nothing for the
 * guest, because compiled code does exactly what the interpreter does.
 */
final class Compiler {
  private static final int SLOTS = 2048;
  private static final int PAGE_SIZE = 4096;

  /** HotSpot needs about 10 ms to optimise a region, so only code that runs a lot is worth it. */
  private static final int USES_BEFORE_COMPILING = 10_000;

  private static final int LARGEST_REGION = 60;

  /** HotSpot never compiles a longer method. */
  private static final int LONGEST_METHOD = 8000;

  private static final MethodHandles.Lookup LOOKUP = MethodHandles.lookup();
  private static final ClassDesc NAME =
      ClassDesc.of(Compiler.class.getPackageName(), "CompiledRegion");

  /** The compiled code of one page, valid as long as the page keeps its decoded instructions. */
  static final class Page {
    private final long[] instructions;
    private final CompiledCode[] code = new CompiledCode[SLOTS];
    private final int[] uses = new int[SLOTS];

    private Page(final long[] instructions) {
      this.instructions = instructions;
    }
  }

  private record Result(Page page, int slot, CompiledCode code) {}

  private final Page[] pages;
  private final MemorySegment ram;
  private final Queue<Result> results = new ConcurrentLinkedQueue<>();
  private final Executor executor;
  private final int usesBeforeCompiling;

  private Compiler(final Ram ram, final Executor executor, final int usesBeforeCompiling) {
    this.pages = new Page[(int) (ram.size() / PAGE_SIZE)];
    this.ram = ram.segment();
    this.executor = executor;
    this.usesBeforeCompiling = usesBeforeCompiling;
  }

  static Compiler inBackground(final Ram ram) {
    // The thread ends when it is idle, so there is nothing to close.
    final ThreadPoolExecutor executor =
        new ThreadPoolExecutor(
            1,
            1,
            1,
            TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(),
            task -> Thread.ofPlatform().daemon().name("ymir-compiler").unstarted(task));
    executor.allowCoreThreadTimeOut(true);
    return new Compiler(ram, executor, USES_BEFORE_COMPILING);
  }

  static Compiler eager(final Ram ram) {
    return new Compiler(ram, Runnable::run, 1);
  }

  /** The compiled code of the page at this offset in RAM, which has these instructions. */
  Page page(final long ramOffset, final long[] instructions) {
    final int number = (int) (ramOffset >>> 12);
    Page page = pages[number];
    if (page == null || page.instructions != instructions) {
      page = new Page(instructions);
      pages[number] = page;
    }
    return page;
  }

  /** Makes finished code available. */
  void collect() {
    Result result = results.poll();
    while (result != null) {
      result.page().code[result.slot()] = result.code();
      result = results.poll();
    }
  }

  /** Called when execution jumps to an instruction. Returns null if it is not compiled. */
  CompiledCode enter(final Page page, final long ramOffset, final long pc) {
    final int slot = (int) pc >>> 1 & SLOTS - 1;
    final CompiledCode code = page.code[slot];
    if (code != null || page.uses[slot] >= usesBeforeCompiling) {
      return code;
    }
    page.uses[slot]++;
    if (page.uses[slot] < usesBeforeCompiling) {
      return null;
    }
    request(page, ramOffset, slot);
    return page.code[slot];
  }

  private void request(final Page page, final long ramOffset, final int slot) {
    final byte[] bytes = ram.asSlice(ramOffset, PAGE_SIZE).toArray(ValueLayout.JAVA_BYTE);
    executor.execute(
        () ->
            compile(bytes, slot * 2).ifPresent(code -> results.add(new Result(page, slot, code))));
    collect();
  }

  /** Returns nothing if the first instruction cannot be compiled. */
  static Optional<CompiledCode> compile(final byte[] page, final int entry) {
    int size = LARGEST_REGION;
    CodeRegion region = CodeRegion.discover(page, entry, size);
    if (region.blocks().isEmpty()) {
      return Optional.empty();
    }
    byte[] classFile = CodeGenerator.generate(region, NAME);
    while (CodeGenerator.methodLength(classFile) > LONGEST_METHOD && size > 1) {
      size /= 2;
      region = CodeRegion.discover(page, entry, size);
      classFile = CodeGenerator.generate(region, NAME);
    }
    return Optional.of(load(classFile));
  }

  private static CompiledCode load(final byte[] classFile) {
    try {
      final MethodHandles.Lookup hidden = LOOKUP.defineHiddenClass(classFile, true);
      return (CompiledCode) hidden.lookupClass().getDeclaredConstructor().newInstance();
    } catch (final ReflectiveOperationException e) {
      throw new IllegalStateException("Generated code is not a valid class", e);
    }
  }
}
