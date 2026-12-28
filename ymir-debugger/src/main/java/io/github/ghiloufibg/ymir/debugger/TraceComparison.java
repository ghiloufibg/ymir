package io.github.ghiloufibg.ymir.debugger;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Iterator;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/** Finds where two instruction traces part. */
public final class TraceComparison {
  private static final int CONTEXT_LINES = 5;

  /** Spike also logs writes to control registers, for example "c768_mstatus 0x...". */
  private static final Pattern CONTROL_REGISTER_WRITE = Pattern.compile(" c\\d+_\\w+ +0x[0-9a-f]+");

  /**
   * The first difference.
   *
   * @param line counted from 1
   * @param context the identical lines just before
   */
  public record Difference(long line, List<String> context, String expected, String actual) {
    @Override
    public String toString() {
      return "Traces differ at instruction %d%n  ... %s%n  expected %s%n  actual   %s"
          .formatted(line, String.join("%n      ".formatted(), context), expected, actual);
    }
  }

  private TraceComparison() {}

  /** Skips Spike's boot ROM: everything before the program's entry point. */
  public static Iterator<String> from(final Iterator<String> trace, final long entry) {
    final String marker = " 0x%016x (".formatted(entry);
    while (trace.hasNext()) {
      final String line = trace.next();
      if (line.contains(marker)) {
        return new Iterator<>() {
          private boolean first = true;

          @Override
          public boolean hasNext() {
            return first || trace.hasNext();
          }

          @Override
          public String next() {
            final String next = first ? line : trace.next();
            first = false;
            return next;
          }
        };
      }
    }
    return trace;
  }

  /** Compares until either trace ends. */
  public static Optional<Difference> firstDifference(
      final Iterator<String> expected, final Iterator<String> actual) {
    final Deque<String> context = new ArrayDeque<>();
    long line = 0;
    while (expected.hasNext() && actual.hasNext()) {
      line++;
      final String expectedLine = normalize(expected.next());
      final String actualLine = normalize(actual.next());
      if (!expectedLine.equals(actualLine)) {
        return Optional.of(new Difference(line, List.copyOf(context), expectedLine, actualLine));
      }
      context.addLast(expectedLine);
      if (context.size() > CONTEXT_LINES) {
        context.removeFirst();
      }
    }
    return Optional.empty();
  }

  private static String normalize(final String line) {
    return CONTROL_REGISTER_WRITE.matcher(line).replaceAll("").strip();
  }
}
