package io.github.ghiloufibg.ymir.tests;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** Runs the reference simulator, configured with the same features as Ymir. */
final class Spike {
  private static final List<String> OPTIONS =
      List.of("--isa=rv64imafdc_zicntr_zicclsm", "--triggers=0", "-m16");

  private Spike() {}

  static void run(final String... arguments) throws IOException, InterruptedException {
    final List<String> command = new ArrayList<>();
    command.add(Fixtures.path("spike/bin/spike").toString());
    command.addAll(OPTIONS);
    command.addAll(List.of(arguments));
    final Process process =
        new ProcessBuilder(command)
            .redirectErrorStream(true)
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .start();
    if (!process.waitFor(60, TimeUnit.SECONDS)) {
      process.destroyForcibly();
      throw new AssertionError("Spike did not finish: " + command);
    }
  }
}
