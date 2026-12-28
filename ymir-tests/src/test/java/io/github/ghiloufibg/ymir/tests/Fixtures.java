package io.github.ghiloufibg.ymir.tests;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Files built by scripts/fixtures.sh. A missing one fails the test, never skips it. */
final class Fixtures {
  private static final Path ROOT = Path.of(System.getProperty("ymir.fixtures", "../fixtures"));

  private Fixtures() {}

  static Path path(final String name) {
    final Path path = ROOT.resolve(name);
    if (!Files.exists(path)) {
      throw new AssertionError(path + " is missing. Run scripts/fixtures.sh to build it.");
    }
    return path;
  }

  /** Files of a directory whose name starts with one of the prefixes, sorted. */
  static List<Path> list(final String directory, final String... prefixes) {
    try (var files = Files.list(path(directory))) {
      final List<Path> found =
          files
              .filter(file -> List.of(prefixes).stream().anyMatch(name(file)::startsWith))
              .sorted()
              .toList();
      if (found.isEmpty()) {
        throw new AssertionError("No fixtures " + List.of(prefixes) + " in " + directory);
      }
      return found;
    } catch (final IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  static String name(final Path path) {
    return path.getFileName().toString();
  }
}
