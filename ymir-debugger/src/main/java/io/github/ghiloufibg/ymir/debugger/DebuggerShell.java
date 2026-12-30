package io.github.ghiloufibg.ymir.debugger;

import io.github.ghiloufibg.ymir.core.YmirImageException;
import io.github.ghiloufibg.ymir.cpu.Decoder;
import io.github.ghiloufibg.ymir.cpu.Hart;
import io.github.ghiloufibg.ymir.machine.Machine;
import io.github.ghiloufibg.ymir.machine.SnapshotWriter;
import io.github.ghiloufibg.ymir.machine.StopReason;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.stream.LongStream;

/** The debugger's command line. */
public final class DebuggerShell {
  private static final String PROMPT = "(ymir) ";
  private static final String HELP =
      """
      break ADDRESS         stop before the instruction at an address or symbol
      delete ADDRESS        remove a breakpoint
      breakpoints           list breakpoints
      continue [CYCLES]     run to the next breakpoint
      step [COUNT]          execute instructions
      registers             show the registers
      floating              show the floating-point registers
      control [NAME]        show control registers
      hart [N]              list the harts, or look at one until execution goes on
      memory ADDRESS [N]    show N bytes of virtual memory
      physical ADDRESS [N]  show N bytes of physical memory
      list [ADDRESS] [N]    disassemble N instructions
      type TEXT             type a line on the guest's console
      save FILE             save the machine, to go on later with --restore
      quit                  leave Ymir
      Commands can be shortened to their first letters. Numbers are decimal, or 0x hexadecimal.
      """;

  /** A mistake in a command, shown to the user. */
  private static final class CommandException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    private CommandException(final String message) {
      super(message);
    }
  }

  private final Machine machine;
  private final Debugger debugger;
  private final SymbolTable symbols;
  private final Disassembler disassembler;
  private final BufferedReader input;
  private final PrintStream output;
  private Optional<StopReason> stopped = Optional.empty();

  public DebuggerShell(
      final Machine machine,
      final SymbolTable symbols,
      final BufferedReader input,
      final PrintStream output) {
    this.machine = machine;
    this.debugger = new Debugger(machine);
    this.symbols = symbols;
    this.disassembler = new Disassembler(symbols);
    this.input = input;
    this.output = output;
  }

  /** Reads commands until the user quits or the guest stops the machine. */
  public Optional<StopReason> run() {
    showInstruction(hart().pc());
    while (stopped.isEmpty()) {
      output.print(PROMPT);
      output.flush();
      final String line = readLine();
      if (line == null) {
        return Optional.empty();
      }
      final String[] words = line.strip().split("\\s+", 2);
      if (!words[0].isEmpty()) {
        if ("quit".startsWith(words[0])) {
          return Optional.empty();
        }
        try {
          execute(words[0], words.length > 1 ? words[1] : "");
        } catch (final CommandException e) {
          output.println(e.getMessage());
        }
      }
    }
    return stopped;
  }

  private String readLine() {
    try {
      return input.readLine();
    } catch (final IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private Hart hart() {
    return debugger.hart();
  }

  private void execute(final String command, final String arguments) {
    if ("breakpoints".equals(command)) {
      LongStream.of(debugger.breakpoints()).mapToObj(symbols::describe).forEach(output::println);
    } else if ("break".startsWith(command)) {
      final long address = address(arguments);
      debugger.addBreakpoint(address);
      output.println("Breakpoint at " + symbols.describe(address));
    } else if ("delete".startsWith(command)) {
      final boolean found = debugger.removeBreakpoint(address(arguments));
      output.println(found ? "Deleted" : "There is no breakpoint there");
    } else if ("continue".startsWith(command)) {
      resume(arguments.isEmpty() ? Long.MAX_VALUE : number(arguments));
    } else if ("control".startsWith(command)) {
      showControlRegisters(arguments);
    } else if ("step".startsWith(command)) {
      step(arguments.isEmpty() ? 1 : number(arguments));
    } else if ("registers".startsWith(command)) {
      showRegisters();
    } else if ("floating".startsWith(command)) {
      showFloatingPointRegisters();
    } else if ("memory".startsWith(command)) {
      showMemory(arguments, false);
    } else if ("physical".startsWith(command)) {
      showMemory(arguments, true);
    } else if ("list".startsWith(command)) {
      list(arguments);
    } else if ("type".startsWith(command)) {
      for (final byte value : (arguments + "\n").getBytes(StandardCharsets.UTF_8)) {
        machine.type(value);
      }
    } else if ("save".startsWith(command)) {
      save(arguments);
    } else if ("help".startsWith(command)) {
      output.print(HELP);
    } else if ("hart".startsWith(command)) {
      showHarts(arguments);
    } else {
      throw new CommandException("Unknown command: " + command + ". Try help.");
    }
  }

  private void showHarts(final String number) {
    if (!number.isEmpty()) {
      final long id = number(number);
      if (id < 0 || id >= machine.harts().size()) {
        throw new CommandException("There is no hart " + number);
      }
      debugger.select(machine.harts().get((int) id));
    }
    for (final Hart hart : machine.harts()) {
      output.printf(
          "%s hart %d  %s%s%n",
          hart == hart() ? "*" : " ",
          hart.id(),
          symbols.describe(hart.pc()),
          hart.isWaiting() ? "  asleep" : "");
    }
  }

  private void save(final String file) {
    if (file.isEmpty()) {
      throw new CommandException("A file name is needed");
    }
    try {
      SnapshotWriter.save(machine, Path.of(file));
      output.println("Saved to " + file);
    } catch (final YmirImageException e) {
      throw new CommandException(e.getMessage());
    }
  }

  private long address(final String text) {
    if (text.isEmpty()) {
      throw new CommandException("An address or a symbol is needed");
    }
    final OptionalLong symbol = symbols.address(text);
    return symbol.isPresent() ? symbol.getAsLong() : number(text);
  }

  private static long number(final String text) {
    try {
      return text.startsWith("0x")
          ? Long.parseUnsignedLong(text.substring(2), 16)
          : Long.parseLong(text);
    } catch (final NumberFormatException e) {
      throw new CommandException("Neither a number nor a known symbol: " + text);
    }
  }

  private void resume(final long maxCycles) {
    final Debugger.Stop stop = debugger.resume(maxCycles);
    output.println();
    stop.reason().ifPresent(this::report);
    showNext(stop.pc());
  }

  /** The cycle limit and idling leave the machine usable. The other reasons end the session. */
  private void report(final StopReason reason) {
    output.println("Stopped: " + reason);
    if (reason != StopReason.CYCLE_LIMIT && reason != StopReason.IDLE) {
      stopped = Optional.of(reason);
    }
  }

  private void step(final long count) {
    for (long i = 0; i < count && stopped.isEmpty(); i++) {
      final Optional<StopReason> reason = debugger.step();
      if (reason.isPresent()) {
        report(reason.get());
        return;
      }
      showNext(hart().pc());
    }
  }

  private void showNext(final long address) {
    if (machine.harts().size() > 1) {
      output.print("hart " + hart().id() + "  ");
    }
    showInstruction(address);
  }

  private int showInstruction(final long address) {
    final OptionalInt raw = debugger.readInstruction(address);
    if (raw.isEmpty()) {
      output.println(symbols.describe(address) + ": not mapped");
      return 0;
    }
    final boolean compressed = Decoder.isCompressed(raw.getAsInt());
    final int bits = compressed ? raw.getAsInt() & 0xFFFF : raw.getAsInt();
    output.printf(
        "%s: %-8s  %s%n",
        symbols.describe(address),
        (compressed ? "%04x" : "%08x").formatted(bits),
        disassembler.disassemble(bits, address));
    return compressed ? 2 : 4;
  }

  private void list(final String arguments) {
    final String[] words = arguments.split("\\s+");
    long address = words[0].isEmpty() ? hart().pc() : address(words[0]);
    final long count = words.length > 1 ? number(words[1]) : 10;
    for (long i = 0; i < count; i++) {
      final int length = showInstruction(address);
      if (length == 0) {
        return;
      }
      address += length;
    }
  }

  private void showRegisters() {
    output.println("pc   " + symbols.describe(hart().pc()));
    for (int i = 1; i < 32; i++) {
      output.printf(
          "%-4s 0x%016x%s",
          Disassembler.registerName(i), hart().register(i), i % 4 == 0 ? "\n" : "  ");
    }
    output.println();
  }

  /** The number is the double precision value, unless the upper half marks it as single. */
  private void showFloatingPointRegisters() {
    for (int i = 0; i < 32; i++) {
      final long bits = hart().floatingPointRegister(i);
      final boolean isSingle = bits >>> 32 == 0xFFFF_FFFFL;
      output.printf(
          "%-4s 0x%016x  %s%n",
          Disassembler.floatingPointRegisterName(i),
          bits,
          isSingle ? Float.intBitsToFloat((int) bits) + "f" : Double.longBitsToDouble(bits));
    }
  }

  private void showControlRegisters(final String name) {
    if (name.isEmpty()) {
      output.println("privilege  " + hart().control().privilege());
      ControlRegisterNames.all().forEach(this::showControlRegister);
      return;
    }
    final int number =
        ControlRegisterNames.number(name)
            .orElseThrow(() -> new CommandException("Unknown control register: " + name));
    showControlRegister(name, number);
  }

  private void showControlRegister(final String name, final int number) {
    output.printf("%-10s 0x%016x%n", name, hart().control().read(number));
  }

  private void showMemory(final String arguments, final boolean physical) {
    final String[] words = arguments.split("\\s+");
    final long start = address(words[0]);
    final long count = words.length > 1 ? number(words[1]) : 64;
    for (long line = 0; line < count; line += 16) {
      final StringBuilder hex = new StringBuilder();
      final StringBuilder text = new StringBuilder();
      for (long i = line; i < Math.min(line + 16, count); i++) {
        final OptionalInt value =
            physical ? debugger.readPhysicalByte(start + i) : debugger.readByte(start + i);
        hex.append(value.isPresent() ? "%02x ".formatted(value.getAsInt()) : "-- ");
        final int character = value.orElse(0);
        text.append(character >= 32 && character < 127 ? (char) character : '.');
      }
      output.printf("0x%016x  %-48s %s%n", start + line, hex, text);
    }
  }
}
