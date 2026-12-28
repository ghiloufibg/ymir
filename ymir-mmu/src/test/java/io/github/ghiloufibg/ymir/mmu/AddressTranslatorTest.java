package io.github.ghiloufibg.ymir.mmu;

import static io.github.ghiloufibg.ymir.mmu.AddressTranslator.ACCESS_FAULT;
import static io.github.ghiloufibg.ymir.mmu.AddressTranslator.PAGE_FAULT;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.ghiloufibg.ymir.memory.Ram;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Every case runs with the TLB on and off, and translates twice, so that hits are tested too. */
@ParameterizedClass
@ValueSource(booleans = {true, false})
class AddressTranslatorTest {
  private static final long BASE = 0x8000_0000L;
  private static final long ROOT = BASE;
  private static final long MIDDLE = BASE + 0x1000;
  private static final long LAST = BASE + 0x2000;
  private static final long PAGE = BASE + 0x5000;

  /** Index 1 at every level. */
  private static final long ADDRESS = 1L << 30 | 1L << 21 | 1L << 12;

  private static final int V = 1;
  private static final int R = 2;
  private static final int W = 4;
  private static final int X = 8;
  private static final int U = 16;
  private static final int A = 64;
  private static final int D = 128;
  private static final int ALL = V | R | W | X | A | D;

  private final AddressTranslator translator;
  private final Ram ram = new Ram(BASE, 4L << 20);

  AddressTranslatorTest(final boolean tlbEnabled) {
    translator = new AddressTranslator(ram, tlbEnabled);
  }

  @BeforeEach
  void mapOnePage() {
    entry(ROOT, MIDDLE, V);
    entry(MIDDLE, LAST, V);
    translator.protection().setAddress(0, -1);
    translator.protection().setConfiguration(0, 0x1F);
    translator.setSatp(8L << 60 | ROOT >>> 12);
  }

  @AfterEach
  void closeRam() {
    ram.close();
  }

  private void entry(final long table, final long target, final long flags) {
    ram.write(table + 8, 8, target >>> 12 << 10 | flags);
    translator.tlb().flush();
  }

  private long translate(final int access, final int context, final long address) {
    final long first = translator.translate(access, context, address, 1);
    assertThat(translator.translate(access, context, address, 1)).isEqualTo(first);
    return first;
  }

  @Test
  void every_permission_combination_in_every_mode() {
    for (int flags = 0; flags < 256; flags++) {
      for (int access = 0; access < Access.COUNT; access++) {
        for (int context = Context.USER; context <= Context.SUPERVISOR_USER_ACCESS; context++) {
          entry(LAST, PAGE, flags);

          assertThat(translate(access, context, ADDRESS + 0x123))
              .as("flags %02x access %d context %d", flags, access, context)
              .isEqualTo(isAllowed(flags, access, context) ? PAGE + 0x123 : PAGE_FAULT);
        }
      }
    }
  }

  /** The rules of section 4.3.2, written independently of the implementation. */
  private static boolean isAllowed(final int flags, final int access, final int context) {
    final boolean valid = (flags & V) != 0 && !((flags & W) != 0 && (flags & R) == 0);
    final boolean user = (flags & U) != 0;
    final boolean mode =
        context == Context.USER
            ? user
            : !user || (context == Context.SUPERVISOR_USER_ACCESS && access != Access.EXECUTE);
    final boolean permission =
        switch (access) {
          case Access.READ -> (flags & R) != 0;
          case Access.WRITE -> (flags & W) != 0 && (flags & D) != 0;
          default -> (flags & X) != 0;
        };
    return valid && mode && permission && (flags & A) != 0;
  }

  @Test
  void executable_pages_are_readable_with_mxr() {
    entry(LAST, PAGE, V | X | A);
    assertThat(translate(Access.READ, Context.SUPERVISOR, ADDRESS)).isEqualTo(PAGE_FAULT);

    translator.setExecutableReadable(true);
    assertThat(translate(Access.READ, Context.SUPERVISOR, ADDRESS)).isEqualTo(PAGE);

    translator.setExecutableReadable(false);
    assertThat(translate(Access.READ, Context.SUPERVISOR, ADDRESS)).isEqualTo(PAGE_FAULT);
  }

  @Test
  void superpages_keep_the_low_address_bits() {
    entry(MIDDLE, BASE + (2L << 20), ALL);
    assertThat(translate(Access.READ, Context.SUPERVISOR, ADDRESS + 0x12_3456))
        .isEqualTo(BASE + (2L << 20) + 0x1000 + 0x12_3456);

    entry(ROOT, BASE, ALL);
    assertThat(translate(Access.READ, Context.SUPERVISOR, (1L << 30) + 0x12_3456))
        .isEqualTo(BASE + 0x12_3456);
  }

  @Test
  void misaligned_superpages_fault() {
    entry(MIDDLE, BASE + 0x1000, ALL);
    assertThat(translate(Access.READ, Context.SUPERVISOR, ADDRESS)).isEqualTo(PAGE_FAULT);

    entry(ROOT, BASE + (2L << 20), ALL);
    assertThat(translate(Access.READ, Context.SUPERVISOR, ADDRESS)).isEqualTo(PAGE_FAULT);
  }

  @ParameterizedTest
  @ValueSource(longs = {1L << 38, 1L << 39, 1L << 62, Long.MIN_VALUE})
  void nonCanonicalAddressesFault(final long bit) {
    entry(LAST, PAGE, ALL);

    assertThat(translate(Access.READ, Context.SUPERVISOR, ADDRESS | bit)).isEqualTo(PAGE_FAULT);
  }

  @Test
  void pointers_and_leaves_with_reserved_bits_fault() {
    entry(LAST, PAGE, ALL);
    for (final int reserved : new int[] {U, A, D}) {
      entry(ROOT, MIDDLE, V | reserved);
      assertThat(translate(Access.READ, Context.SUPERVISOR, ADDRESS)).isEqualTo(PAGE_FAULT);
    }
    entry(ROOT, MIDDLE, V);
    entry(LAST, PAGE, ALL | 1L << 63);
    assertThat(translate(Access.READ, Context.SUPERVISOR, ADDRESS)).isEqualTo(PAGE_FAULT);
    entry(LAST, MIDDLE, V);
    assertThat(translate(Access.READ, Context.SUPERVISOR, ADDRESS)).isEqualTo(PAGE_FAULT);
  }

  @Test
  void a_table_outside_ram_is_an_access_fault() {
    entry(ROOT, 0x1000, V);

    assertThat(translate(Access.READ, Context.SUPERVISOR, ADDRESS)).isEqualTo(ACCESS_FAULT);
  }

  @Test
  void machine_mode_ignores_paging() {
    assertThat(translate(Access.EXECUTE, Context.MACHINE, PAGE + 4)).isEqualTo(PAGE + 4);
  }

  @Test
  void flushing_an_address_makes_a_new_mapping_visible() {
    entry(LAST, PAGE, ALL);
    assertThat(translate(Access.READ, Context.SUPERVISOR, ADDRESS)).isEqualTo(PAGE);

    ram.write(LAST + 8, 8, 0);
    translator.flushAddress(ADDRESS);

    assertThat(translate(Access.READ, Context.SUPERVISOR, ADDRESS)).isEqualTo(PAGE_FAULT);
  }

  @Test
  void flushing_any_address_of_a_superpage_flushes_all_of_it() {
    entry(MIDDLE, BASE + (2L << 20), ALL);
    translate(Access.READ, Context.SUPERVISOR, ADDRESS);

    ram.write(MIDDLE + 8, 8, 0);
    translator.flushAddress(ADDRESS + 0x10_0000);

    assertThat(translate(Access.READ, Context.SUPERVISOR, ADDRESS)).isEqualTo(PAGE_FAULT);
  }

  @Test
  void unsupported_paging_modes_are_ignored() {
    final long before = translator.satp();

    translator.setSatp(9L << 60 | 5);

    assertThat(translator.satp()).isEqualTo(before);
  }

  @Test
  void protection_applies_after_translation_and_to_page_tables() {
    entry(LAST, PAGE, ALL);
    // Entry 0 covers one word of the page without any permission, entry 1 allows the rest.
    protect(0, PAGE + 8 >>> 2, 0x10);
    protect(1, -1, 0x1F);
    assertThat(translate(Access.READ, Context.SUPERVISOR, ADDRESS)).isEqualTo(PAGE);
    assertThat(translate(Access.READ, Context.SUPERVISOR, ADDRESS + 8)).isEqualTo(ACCESS_FAULT);
    assertThat(translate(Access.READ, Context.MACHINE, PAGE + 8)).isEqualTo(PAGE + 8);

    protect(0, LAST + 0x7FF >>> 2, 0x18);
    assertThat(translate(Access.READ, Context.SUPERVISOR, ADDRESS)).isEqualTo(ACCESS_FAULT);
  }

  @Test
  void locked_protection_binds_machine_mode_and_cannot_change() {
    protect(0, PAGE + 8 >>> 2, 0x90);
    assertThat(translate(Access.READ, Context.MACHINE, PAGE + 8)).isEqualTo(ACCESS_FAULT);

    protect(0, -1, 0x1F);
    assertThat(translate(Access.READ, Context.MACHINE, PAGE + 8)).isEqualTo(ACCESS_FAULT);
  }

  @Test
  void without_a_matching_entry_only_machine_mode_has_access() {
    protect(0, 0, 0);
    translator.setSatp(0);

    assertThat(translate(Access.READ, Context.MACHINE, PAGE)).isEqualTo(PAGE);
    assertThat(translate(Access.READ, Context.SUPERVISOR, PAGE)).isEqualTo(ACCESS_FAULT);
  }

  private void protect(final int entry, final long address, final int configuration) {
    translator.protection().setAddress(entry, address);
    translator.protection().setConfiguration(entry, configuration);
    translator.protectionChanged();
  }
}
