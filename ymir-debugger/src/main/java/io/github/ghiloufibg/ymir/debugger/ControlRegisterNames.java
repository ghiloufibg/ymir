package io.github.ghiloufibg.ymir.debugger;

import io.github.ghiloufibg.ymir.cpu.Csr;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.OptionalInt;

/** Names of the control registers worth showing. */
final class ControlRegisterNames {
  private static final Map<String, Integer> NUMBERS = numbers();

  private ControlRegisterNames() {}

  private static Map<String, Integer> numbers() {
    final Map<String, Integer> numbers = new LinkedHashMap<>();
    numbers.put("mstatus", Csr.MSTATUS);
    numbers.put("mepc", Csr.MEPC);
    numbers.put("mcause", Csr.MCAUSE);
    numbers.put("mtval", Csr.MTVAL);
    numbers.put("mtvec", Csr.MTVEC);
    numbers.put("mscratch", Csr.MSCRATCH);
    numbers.put("mie", Csr.MIE);
    numbers.put("mip", Csr.MIP);
    numbers.put("medeleg", Csr.MEDELEG);
    numbers.put("mideleg", Csr.MIDELEG);
    numbers.put("mcounteren", Csr.MCOUNTEREN);
    numbers.put("misa", Csr.MISA);
    numbers.put("mhartid", Csr.MHARTID);
    numbers.put("sstatus", Csr.SSTATUS);
    numbers.put("sepc", Csr.SEPC);
    numbers.put("scause", Csr.SCAUSE);
    numbers.put("stval", Csr.STVAL);
    numbers.put("stvec", Csr.STVEC);
    numbers.put("sscratch", Csr.SSCRATCH);
    numbers.put("sie", Csr.SIE);
    numbers.put("sip", Csr.SIP);
    numbers.put("scounteren", Csr.SCOUNTEREN);
    numbers.put("satp", Csr.SATP);
    numbers.put("fcsr", Csr.FCSR);
    numbers.put("cycle", Csr.CYCLE);
    numbers.put("time", Csr.TIME);
    numbers.put("instret", Csr.INSTRET);
    return Collections.unmodifiableMap(numbers);
  }

  static Map<String, Integer> all() {
    return NUMBERS;
  }

  static OptionalInt number(final String name) {
    final Integer number = NUMBERS.get(name);
    return number == null ? OptionalInt.empty() : OptionalInt.of(number);
  }

  static String name(final int number) {
    return NUMBERS.entrySet().stream()
        .filter(entry -> entry.getValue() == number)
        .map(Map.Entry::getKey)
        .findFirst()
        .orElseGet(() -> "0x%x".formatted(number));
  }
}
