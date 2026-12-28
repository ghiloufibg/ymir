package io.github.ghiloufibg.ymir.cpu;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.ghiloufibg.ymir.cpu.SoftFloat.Format;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** The architecture tests cover much more. These find the exact line. */
class SoftFloatTest {
  private static final int INEXACT = 1;
  private static final int UNDERFLOW = 2;
  private static final int OVERFLOW = 4;
  private static final int DIVIDE_BY_ZERO = 8;
  private static final int INVALID = 16;
  private static final long NAN = 0x7FF8_0000_0000_0000L;
  private static final long SIGNALING_NAN = 0x7FF0_0000_0000_0001L;

  private final SoftFloat arithmetic = new SoftFloat();

  private static long bits(final double value) {
    return Double.doubleToRawLongBits(value);
  }

  private static long bits(final float value) {
    return Integer.toUnsignedLong(Float.floatToRawIntBits(value));
  }

  private static double value(final long bits) {
    return Double.longBitsToDouble(bits);
  }

  /** Java rounds to nearest, so it can check that mode for the calculation with integers. */
  @Test
  void agrees_with_java_when_rounding_to_nearest() {
    final Random random = new Random(4);
    for (int i = 0; i < 200_000; i++) {
      final double a = value(random.nextLong());
      final double b = i % 2 == 0 ? value(random.nextLong()) : a * (1 + random.nextGaussian());
      final double c = -a * b * (1 + random.nextInt(3) * 0x1p-50);
      final float d = Float.intBitsToFloat(random.nextInt());
      final float e = i % 2 == 0 ? Float.intBitsToFloat(random.nextInt()) : d / 3;

      check(arithmetic.add(Format.DOUBLE, bits(a), bits(b), 0), a + b);
      check(arithmetic.multiply(Format.DOUBLE, bits(a), bits(b), 0), a * b);
      check(arithmetic.divide(Format.DOUBLE, bits(a), bits(b), 0), a / b);
      check(arithmetic.squareRoot(Format.DOUBLE, bits(a), 0), Math.sqrt(a));
      check(arithmetic.multiplyAdd(Format.DOUBLE, bits(a), bits(b), bits(c), 0), Math.fma(a, b, c));
      check(arithmetic.convert(Format.SINGLE, Format.DOUBLE, bits(d), 0), (double) d);
      check(arithmetic.add(Format.SINGLE, bits(d), bits(e), 0), d + e);
      check(arithmetic.multiply(Format.SINGLE, bits(d), bits(e), 0), d * e);
      check(arithmetic.divide(Format.SINGLE, bits(d), bits(e), 0), d / e);
      check(arithmetic.convert(Format.DOUBLE, Format.SINGLE, bits(a), 0), (float) a);
    }
  }

  /** Clears the flags, because with the inexact flag set the host does the work. */
  private void check(final long actual, final double expected) {
    arithmetic.setFlags(0);
    assertThat(actual).isEqualTo(Double.isNaN(expected) ? NAN : bits(expected));
  }

  private void check(final long actual, final float expected) {
    arithmetic.setFlags(0);
    assertThat(actual).isEqualTo(Float.isNaN(expected) ? 0x7FC0_0000L : bits(expected));
  }

  @ParameterizedTest
  @CsvSource({
    // to even, toward zero, down, up, to the larger magnitude
    "2.5, 2, 2, 2, 3, 3",
    "3.5, 4, 3, 3, 4, 4",
    "-2.5, -2, -2, -3, -2, -3",
    "0.25, 0, 0, 0, 1, 0",
    "-0.75, -1, 0, -1, 0, -1",
  })
  void roundsToIntegers(
      final double value,
      final long nearest,
      final long towardZero,
      final long down,
      final long up,
      final long nearestAway) {
    final long[] expected = {nearest, towardZero, down, up, nearestAway};
    for (int mode = 0; mode < expected.length; mode++) {
      assertThat(arithmetic.toLong(Format.DOUBLE, bits(value), mode))
          .as("mode %d", mode)
          .isEqualTo(expected[mode]);
    }
    assertThat(arithmetic.flags()).isEqualTo(INEXACT);
  }

  @Test
  void rounds_sums_in_every_direction() {
    final long one = bits(1.0);
    final long tiny = bits(0x1p-60);

    assertThat(value(arithmetic.add(Format.DOUBLE, one, tiny, SoftFloat.NEAREST_EVEN)))
        .isEqualTo(1.0);
    assertThat(value(arithmetic.add(Format.DOUBLE, one, tiny, SoftFloat.UP)))
        .isEqualTo(Math.nextUp(1.0));
    assertThat(value(arithmetic.subtract(Format.DOUBLE, one, tiny, SoftFloat.TOWARD_ZERO)))
        .isEqualTo(Math.nextDown(1.0));
    assertThat(arithmetic.subtract(Format.DOUBLE, one, one, SoftFloat.DOWN)).isEqualTo(bits(-0.0));
    assertThat(arithmetic.subtract(Format.DOUBLE, one, one, SoftFloat.UP)).isEqualTo(bits(0.0));
  }

  @Test
  void raises_flags() {
    final long largest = bits(Double.MAX_VALUE);
    final long smallest = bits(Double.MIN_VALUE);
    final long zero = bits(0.0);

    assertFlags(0, arithmetic.add(Format.DOUBLE, bits(1.5), bits(2.25), 0), bits(3.75));
    assertFlags(INEXACT, arithmetic.divide(Format.DOUBLE, bits(1.0), bits(3.0), 0), bits(1 / 3.0));
    assertFlags(
        OVERFLOW | INEXACT,
        arithmetic.add(Format.DOUBLE, largest, largest, 0),
        bits(Double.POSITIVE_INFINITY));
    assertFlags(
        OVERFLOW | INEXACT,
        arithmetic.add(Format.DOUBLE, largest, largest, SoftFloat.TOWARD_ZERO),
        largest);
    assertFlags(
        UNDERFLOW | INEXACT, arithmetic.multiply(Format.DOUBLE, smallest, bits(0.5), 0), zero);
    assertFlags(0, arithmetic.multiply(Format.DOUBLE, smallest, bits(2.0), 0), 2);
    assertFlags(
        DIVIDE_BY_ZERO,
        arithmetic.divide(Format.DOUBLE, bits(-1.0), zero, 0),
        bits(Double.NEGATIVE_INFINITY));
    assertFlags(INVALID, arithmetic.divide(Format.DOUBLE, zero, zero, 0), NAN);
    assertFlags(INVALID, arithmetic.squareRoot(Format.DOUBLE, bits(-1.0), 0), NAN);
    assertFlags(INVALID, arithmetic.add(Format.DOUBLE, SIGNALING_NAN, zero, 0), NAN);
    assertFlags(0, arithmetic.add(Format.DOUBLE, NAN | 7, zero, 0), NAN);
  }

  private void assertFlags(final int expected, final long result, final long expectedResult) {
    assertThat(arithmetic.flags()).isEqualTo(expected);
    assertThat(result).isEqualTo(expectedResult);
    arithmetic.setFlags(0);
  }

  @Test
  void integers_out_of_range_become_the_nearest_limit() {
    final long huge = bits(1e30);

    assertThat(arithmetic.toInt(Format.DOUBLE, huge, 0)).isEqualTo(Integer.MAX_VALUE);
    assertThat(arithmetic.toLong(Format.DOUBLE, bits(-1e30), 0)).isEqualTo(Long.MIN_VALUE);
    assertThat(arithmetic.toUnsignedLong(Format.DOUBLE, bits(-1.0), 0)).isZero();
    assertThat(arithmetic.toUnsignedInt(Format.DOUBLE, NAN, 0)).isEqualTo(-1);
    assertThat(arithmetic.flags()).isEqualTo(INVALID);
    arithmetic.setFlags(0);
    assertThat(arithmetic.toLong(Format.DOUBLE, bits(-0x1p63), 0)).isEqualTo(Long.MIN_VALUE);
    assertThat(arithmetic.toUnsignedLong(Format.DOUBLE, bits(0x1p63), 0)).isEqualTo(1L << 63);
    assertThat(arithmetic.flags()).isZero();
  }

  @Test
  void compares_and_selects() {
    final long minusZero = bits(-0.0);
    final long zero = bits(0.0);

    assertThat(arithmetic.isEqual(Format.DOUBLE, minusZero, zero)).isTrue();
    assertThat(arithmetic.isLess(Format.DOUBLE, minusZero, zero)).isFalse();
    assertThat(arithmetic.isLess(Format.DOUBLE, bits(-2.0), bits(-1.0))).isTrue();
    assertThat(arithmetic.minimum(Format.DOUBLE, zero, minusZero)).isEqualTo(minusZero);
    assertThat(arithmetic.maximum(Format.DOUBLE, minusZero, zero)).isEqualTo(zero);
    assertThat(arithmetic.maximum(Format.DOUBLE, NAN, bits(-3.0))).isEqualTo(bits(-3.0));
    assertThat(arithmetic.isEqual(Format.DOUBLE, NAN, NAN)).isFalse();
    assertThat(arithmetic.flags()).isZero();
    assertThat(arithmetic.isLess(Format.DOUBLE, NAN, zero)).isFalse();
    assertThat(arithmetic.flags()).isEqualTo(INVALID);
  }
}
