package io.github.ghiloufibg.ymir.cpu;

import io.github.ghiloufibg.ymir.core.StateTransfer;

/**
 * IEEE 754 arithmetic on the bits of single and double precision numbers, with every rounding mode
 * and the accrued exception flags (unprivileged specification, chapters "F" and "D"). Java's own
 * arithmetic always rounds to nearest and never tells whether a result was exact.
 *
 * <p>Between unpacking and rounding, a number is {@code significand * 2^(exponent - 63)}, where the
 * highest bit of the significand is set. Bits that get lost at its low end leave a one in the
 * lowest bit, which is all that rounding needs to know about them.
 */
final class SoftFloat {
  static final int NEAREST_EVEN = 0;
  static final int TOWARD_ZERO = 1;
  static final int DOWN = 2;
  static final int UP = 3;
  static final int NEAREST_MAX_MAGNITUDE = 4;

  private static final int INEXACT = 1;
  private static final int UNDERFLOW = 2;
  private static final int OVERFLOW = 4;
  private static final int DIVIDE_BY_ZERO = 8;
  private static final int INVALID = 16;

  /** A binary interchange format. */
  enum Format {
    SINGLE(23, 8),
    DOUBLE(52, 11);

    private final int fractionBits;
    private final int maxExponent;
    private final int bias;
    private final long signBit;
    private final long infinity;
    private final long fractionMask;
    private final long quietBit;

    Format(final int fractionBits, final int exponentBits) {
      this.fractionBits = fractionBits;
      this.maxExponent = (1 << exponentBits) - 1;
      this.bias = maxExponent >> 1;
      this.signBit = 1L << (fractionBits + exponentBits);
      this.infinity = (long) maxExponent << fractionBits;
      this.fractionMask = (1L << fractionBits) - 1;
      this.quietBit = 1L << (fractionBits - 1);
    }

    long signBit() {
      return signBit;
    }

    long nan() {
      return infinity | quietBit;
    }

    private long magnitude(final long value) {
      return value & (signBit - 1);
    }

    private boolean isNegative(final long value) {
      return (value & signBit) != 0;
    }

    private boolean isNan(final long value) {
      return magnitude(value) > infinity;
    }

    private boolean isSignalingNan(final long value) {
      return isNan(value) && (value & quietBit) == 0;
    }

    private boolean isInfinite(final long value) {
      return magnitude(value) == infinity;
    }

    private boolean isZero(final long value) {
      return magnitude(value) == 0;
    }

    private long signed(final boolean negative, final long magnitude) {
      return negative ? magnitude | signBit : magnitude;
    }

    /** Of a finite number that is not zero, like {@link #significand}. */
    private int exponent(final long value) {
      final int biased = (int) (magnitude(value) >>> fractionBits);
      return biased != 0
          ? biased - bias
          : 1 - bias - (Long.numberOfLeadingZeros(value & fractionMask) - (63 - fractionBits));
    }

    private long significand(final long value) {
      final long fraction = value & fractionMask;
      final boolean normal = magnitude(value) >>> fractionBits != 0;
      return normal
          ? (fraction | 1L << fractionBits) << (63 - fractionBits)
          : fraction << Long.numberOfLeadingZeros(fraction);
    }
  }

  private int flags;
  private boolean raised;

  void transfer(final StateTransfer state) {
    flags = state.value(flags);
  }

  /** The accrued exceptions, as in the fflags register. */
  int flags() {
    return flags;
  }

  void setFlags(final int value) {
    flags = value;
  }

  /** Returns whether an operation raised a flag since the last call, even one already set. */
  boolean takeRaised() {
    final boolean result = raised;
    raised = false;
    return result;
  }

  private void raise(final int newFlags) {
    flags |= newFlags;
    raised = true;
  }

  /**
   * Whether the host's result can be used. Rounding to nearest is what Java does, and if the
   * inexact flag is set already, a normal result cannot change any flag.
   */
  private boolean allowsHost(final int rounding) {
    return rounding == NEAREST_EVEN && (flags & INEXACT) != 0;
  }

  private static boolean isNormal(final float value) {
    final float magnitude = Math.abs(value);
    return magnitude > Float.MIN_NORMAL && magnitude <= Float.MAX_VALUE;
  }

  private static boolean isNormal(final double value) {
    final double magnitude = Math.abs(value);
    return magnitude > Double.MIN_NORMAL && magnitude <= Double.MAX_VALUE;
  }

  private static float asFloat(final long value) {
    return Float.intBitsToFloat((int) value);
  }

  private static double asDouble(final long value) {
    return Double.longBitsToDouble(value);
  }

  private static long bits(final float value) {
    return Integer.toUnsignedLong(Float.floatToRawIntBits(value));
  }

  private static long bits(final double value) {
    return Double.doubleToRawLongBits(value);
  }

  long add(final Format format, final long a, final long b, final int rounding) {
    if (allowsHost(rounding)) {
      if (format == Format.DOUBLE) {
        final double sum = asDouble(a) + asDouble(b);
        if (isNormal(sum)) {
          return bits(sum);
        }
      } else {
        final float sum = asFloat(a) + asFloat(b);
        if (isNormal(sum)) {
          return bits(sum);
        }
      }
    }
    if (format.isNan(a) || format.isNan(b)) {
      return nan(format, format.isSignalingNan(a) || format.isSignalingNan(b));
    }
    if (format.isInfinite(a)) {
      return format.isInfinite(b) && a != b ? nan(format, true) : a;
    }
    if (format.isInfinite(b)) {
      return b;
    }
    if (format.isZero(a)) {
      return format.isZero(b) ? zeroSum(format, a, b, rounding) : b;
    }
    if (format.isZero(b)) {
      return a;
    }
    return addWide(
        format,
        format.isNegative(a),
        format.exponent(a),
        format.significand(a),
        0,
        format.isNegative(b),
        format.exponent(b),
        format.significand(b),
        rounding);
  }

  long subtract(final Format format, final long a, final long b, final int rounding) {
    return add(format, a, b ^ format.signBit, rounding);
  }

  long multiply(final Format format, final long a, final long b, final int rounding) {
    if (allowsHost(rounding)) {
      if (format == Format.DOUBLE) {
        final double product = asDouble(a) * asDouble(b);
        if (isNormal(product)) {
          return bits(product);
        }
      } else {
        final float product = asFloat(a) * asFloat(b);
        if (isNormal(product)) {
          return bits(product);
        }
      }
    }
    if (format.isNan(a) || format.isNan(b)) {
      return nan(format, format.isSignalingNan(a) || format.isSignalingNan(b));
    }
    final boolean negative = format.isNegative(a) != format.isNegative(b);
    if (format.isInfinite(a) || format.isInfinite(b)) {
      final boolean undefined = format.isZero(a) || format.isZero(b);
      return undefined ? nan(format, true) : format.signed(negative, format.infinity);
    }
    if (format.isZero(a) || format.isZero(b)) {
      return format.signed(negative, 0);
    }
    final long x = format.significand(a);
    final long y = format.significand(b);
    return normalizeAndRound(
        format,
        negative,
        format.exponent(a) + format.exponent(b) + 1,
        Math.unsignedMultiplyHigh(x, y),
        x * y,
        rounding);
  }

  long divide(final Format format, final long a, final long b, final int rounding) {
    if (allowsHost(rounding)) {
      if (format == Format.DOUBLE) {
        final double quotient = asDouble(a) / asDouble(b);
        if (isNormal(quotient)) {
          return bits(quotient);
        }
      } else {
        final float quotient = asFloat(a) / asFloat(b);
        if (isNormal(quotient)) {
          return bits(quotient);
        }
      }
    }
    if (format.isNan(a) || format.isNan(b)) {
      return nan(format, format.isSignalingNan(a) || format.isSignalingNan(b));
    }
    final boolean negative = format.isNegative(a) != format.isNegative(b);
    if (format.isInfinite(a)) {
      return format.isInfinite(b) ? nan(format, true) : format.signed(negative, format.infinity);
    }
    if (format.isInfinite(b)) {
      return format.signed(negative, 0);
    }
    if (format.isZero(b)) {
      if (format.isZero(a)) {
        return nan(format, true);
      }
      raise(DIVIDE_BY_ZERO);
      return format.signed(negative, format.infinity);
    }
    if (format.isZero(a)) {
      return format.signed(negative, 0);
    }
    // Long division of 53-bit numbers, 10 bits at a time so that nothing overflows.
    final long divisor = format.significand(b) >>> 11;
    long remainder = format.significand(a) >>> 11;
    long quotient = 0;
    for (int i = 0; i < 7; i++) {
      quotient = quotient << 10 | remainder / divisor;
      remainder = remainder % divisor << 10;
    }
    // The first digit stands for the units, so the quotient has 60 fractional bits.
    return normalizeAndRound(
        format,
        negative,
        format.exponent(a) - format.exponent(b) + 3,
        quotient,
        remainder,
        rounding);
  }

  long squareRoot(final Format format, final long a, final int rounding) {
    if (allowsHost(rounding)) {
      if (format == Format.DOUBLE) {
        final double root = Math.sqrt(asDouble(a));
        if (isNormal(root)) {
          return bits(root);
        }
      } else {
        // The double root of a float has more than twice the digits, so rounding again is exact.
        final float root = (float) Math.sqrt(asFloat(a));
        if (isNormal(root)) {
          return bits(root);
        }
      }
    }
    if (format.isNan(a)) {
      return nan(format, format.isSignalingNan(a));
    }
    if (format.isZero(a)) {
      return a;
    }
    if (format.isNegative(a)) {
      return nan(format, true);
    }
    if (format.isInfinite(a)) {
      return a;
    }
    // One digit of the root for every two digits of the operand, whose exponent must be even.
    final int exponent = format.exponent(a);
    final long operand = format.significand(a) >>> 11 << (exponent & 1);
    long root = 0;
    long remainder = 0;
    for (int position = 110; position >= 0; position -= 2) {
      remainder = remainder << 2 | (position >= 58 ? operand >>> (position - 58) & 3 : 0);
      final long trial = root << 2 | 1;
      root <<= 1;
      if (remainder >= trial) {
        remainder -= trial;
        root |= 1;
      }
    }
    return normalizeAndRound(format, false, (exponent >> 1) + 8, root, remainder, rounding);
  }

  /** a * b + c, rounded once. */
  long multiplyAdd(
      final Format format, final long a, final long b, final long c, final int rounding) {
    if (allowsHost(rounding)) {
      if (format == Format.DOUBLE) {
        final double sum = Math.fma(asDouble(a), asDouble(b), asDouble(c));
        if (isNormal(sum)) {
          return bits(sum);
        }
      } else {
        final float sum = Math.fma(asFloat(a), asFloat(b), asFloat(c));
        if (isNormal(sum)) {
          return bits(sum);
        }
      }
    }
    final boolean undefinedProduct =
        format.isInfinite(a) && format.isZero(b) || format.isZero(a) && format.isInfinite(b);
    if (format.isNan(a) || format.isNan(b) || format.isNan(c) || undefinedProduct) {
      return nan(
          format,
          undefinedProduct
              || format.isSignalingNan(a)
              || format.isSignalingNan(b)
              || format.isSignalingNan(c));
    }
    final boolean negative = format.isNegative(a) != format.isNegative(b);
    if (format.isInfinite(a) || format.isInfinite(b)) {
      final boolean cancels = format.isInfinite(c) && format.isNegative(c) != negative;
      return cancels ? nan(format, true) : format.signed(negative, format.infinity);
    }
    if (format.isInfinite(c)) {
      return c;
    }
    if (format.isZero(a) || format.isZero(b)) {
      return format.isZero(c) ? zeroSum(format, format.signed(negative, 0), c, rounding) : c;
    }
    final long x = format.significand(a);
    final long y = format.significand(b);
    final int exponent = format.exponent(a) + format.exponent(b) + 1;
    final long high = Math.unsignedMultiplyHigh(x, y);
    final long low = x * y;
    if (format.isZero(c)) {
      return normalizeAndRound(format, negative, exponent, high, low, rounding);
    }
    return addWide(
        format,
        negative,
        exponent,
        high,
        low,
        format.isNegative(c),
        format.exponent(c),
        format.significand(c),
        rounding);
  }

  private static long zeroSum(final Format format, final long a, final long b, final int rounding) {
    return a == b ? a : format.signed(rounding == DOWN, 0);
  }

  /**
   * Adds a 128-bit number, whose highest bit may be clear, and a 64-bit one. No number has more
   * than 106 significant bits, so there is room for a carry and for the bits that decide rounding.
   */
  private long addWide(
      final Format format,
      final boolean negativeA,
      final int exponentA,
      final long highA,
      final long lowA,
      final boolean negativeB,
      final int exponentB,
      final long highB,
      final int rounding) {
    final int exponent = Math.max(exponentA, exponentB);
    final int shiftA = exponent - exponentA + 1;
    final int shiftB = exponent - exponentB + 1;
    final long upperA = shiftA < 64 ? highA >>> shiftA : 0;
    final long lowerA = shiftedLow(highA, lowA, shiftA);
    final long upperB = shiftB < 64 ? highB >>> shiftB : 0;
    final long lowerB = shiftedLow(highB, 0, shiftB);
    if (negativeA == negativeB) {
      final long low = lowerA + lowerB;
      final long carry = Long.compareUnsigned(low, lowerA) < 0 ? 1 : 0;
      return normalizeAndRound(
          format, negativeA, exponent + 1, upperA + upperB + carry, low, rounding);
    }
    final boolean swapped =
        upperA < upperB || upperA == upperB && Long.compareUnsigned(lowerA, lowerB) < 0;
    final long low = swapped ? lowerB - lowerA : lowerA - lowerB;
    final boolean borrows =
        swapped
            ? Long.compareUnsigned(lowerB, lowerA) < 0
            : Long.compareUnsigned(lowerA, lowerB) < 0;
    final long high = (swapped ? upperB - upperA : upperA - upperB) - (borrows ? 1 : 0);
    if ((high | low) == 0) {
      return format.signed(rounding == DOWN, 0);
    }
    return normalizeAndRound(format, negativeA != swapped, exponent + 1, high, low, rounding);
  }

  /** The low half of a 128-bit number after a right shift of at least one. */
  private static long shiftedLow(final long high, final long low, final int shift) {
    if (shift < 64) {
      return high << (64 - shift) | shiftRight(low, shift);
    }
    return shift == 64
        ? high | (low != 0 ? 1 : 0)
        : shiftRight(high | (low != 0 ? 1 : 0), shift - 64);
  }

  /** Shifts right and keeps track of lost ones in the lowest bit. */
  private static long shiftRight(final long value, final int shift) {
    if (shift >= 64) {
      return value != 0 ? 1 : 0;
    }
    return shift == 0 ? value : value >>> shift | (value << (64 - shift) != 0 ? 1 : 0);
  }

  /** The number is {@code high * 2^(exponent - 63)}, plus the low half. It is not zero. */
  private long normalizeAndRound(
      final Format format,
      final boolean negative,
      final int exponent,
      final long high,
      final long low,
      final int rounding) {
    if (high == 0) {
      return normalizeAndRound(format, negative, exponent - 64, low, 0, rounding);
    }
    final int shift = Long.numberOfLeadingZeros(high);
    final long significand = shift == 0 ? high : high << shift | low >>> (64 - shift);
    final long rest = low << shift;
    return round(format, negative, exponent - shift, significand | (rest != 0 ? 1 : 0), rounding);
  }

  private long round(
      final Format format,
      final boolean negative,
      final int exponent,
      final long significand,
      final int rounding) {
    final int biased = exponent + format.bias;
    final int shift = 63 - format.fractionBits;
    if (biased >= format.maxExponent) {
      return overflow(format, negative, rounding);
    }
    if (biased > 0) {
      final long rounded = roundOff(significand, shift, negative, rounding);
      final long result = ((long) (biased - 1) << format.fractionBits) + rounded;
      if (result >= format.infinity) {
        return overflow(format, negative, rounding);
      }
      if (significand << (64 - shift) != 0) {
        raise(INEXACT);
      }
      return format.signed(negative, result);
    }
    final long denormalized = shiftRight(significand, 1 - biased);
    if (denormalized << (64 - shift) != 0) {
      // Tininess is detected after rounding, as if the exponent had no lower limit.
      final boolean reachesNormal =
          biased == 0
              && roundOff(significand, shift, negative, rounding) == 2L << format.fractionBits;
      raise(reachesNormal ? INEXACT : INEXACT | UNDERFLOW);
    }
    return format.signed(negative, roundOff(denormalized, shift, negative, rounding));
  }

  private static long roundOff(
      final long value, final int shift, final boolean negative, final int rounding) {
    final long kept = value >>> shift;
    final long rest = value << (64 - shift);
    return roundsUp(kept, rest, negative, rounding) ? kept + 1 : kept;
  }

  /**
   * @param rest what is cut off, as a 64-bit fraction
   */
  private static boolean roundsUp(
      final long kept, final long rest, final boolean negative, final int rounding) {
    return switch (rounding) {
      case NEAREST_EVEN -> rest < 0 && (rest != Long.MIN_VALUE || (kept & 1) != 0);
      case DOWN -> negative && rest != 0;
      case UP -> !negative && rest != 0;
      case NEAREST_MAX_MAGNITUDE -> rest < 0;
      default -> false;
    };
  }

  private long overflow(final Format format, final boolean negative, final int rounding) {
    raise(OVERFLOW | INEXACT);
    final boolean toLargestFinite = rounding == TOWARD_ZERO || rounding == (negative ? UP : DOWN);
    return format.signed(negative, toLargestFinite ? format.infinity - 1 : format.infinity);
  }

  private long nan(final Format format, final boolean invalid) {
    if (invalid) {
      raise(INVALID);
    }
    return format.nan();
  }

  long convert(final Format from, final Format to, final long value, final int rounding) {
    if (from.isNan(value)) {
      return nan(to, from.isSignalingNan(value));
    }
    final boolean negative = from.isNegative(value);
    if (from.isInfinite(value)) {
      return to.signed(negative, to.infinity);
    }
    if (from.isZero(value)) {
      return to.signed(negative, 0);
    }
    return round(to, negative, from.exponent(value), from.significand(value), rounding);
  }

  long fromLong(final Format format, final long value, final int rounding) {
    final boolean negative = value < 0;
    return fromMagnitude(format, negative, negative ? -value : value, rounding);
  }

  long fromUnsignedLong(final Format format, final long value, final int rounding) {
    return fromMagnitude(format, false, value, rounding);
  }

  private long fromMagnitude(
      final Format format, final boolean negative, final long magnitude, final int rounding) {
    return magnitude == 0 ? 0 : normalizeAndRound(format, negative, 63, magnitude, 0, rounding);
  }

  int toInt(final Format format, final long value, final int rounding) {
    return (int) toInteger(format, value, rounding, Integer.MIN_VALUE, Integer.MAX_VALUE);
  }

  int toUnsignedInt(final Format format, final long value, final int rounding) {
    return (int) toInteger(format, value, rounding, 0, 0xFFFF_FFFFL);
  }

  long toLong(final Format format, final long value, final int rounding) {
    return toInteger(format, value, rounding, Long.MIN_VALUE, Long.MAX_VALUE);
  }

  long toUnsignedLong(final Format format, final long value, final int rounding) {
    return toInteger(format, value, rounding, 0, -1);
  }

  /**
   * Rounds to an integer. One that does not fit becomes the nearest limit, and NaN the upper one.
   *
   * @param max unsigned
   */
  private long toInteger(
      final Format format, final long value, final int rounding, final long min, final long max) {
    if (format.isZero(value)) {
      return 0;
    }
    final boolean negative = format.isNegative(value) && !format.isNan(value);
    final int exponent = format.exponent(value);
    if (format.isNan(value) || exponent > 63) {
      raise(INVALID);
      return negative ? min : max;
    }
    final long significand = format.significand(value);
    final int shift = 63 - exponent;
    final long whole = shift < 64 ? significand >>> shift : 0;
    final long rest =
        shift == 0
            ? 0
            : shift < 64 ? significand << (64 - shift) : shiftRight(significand, shift - 64);
    final long magnitude = roundsUp(whole, rest, negative, rounding) ? whole + 1 : whole;
    if (Long.compareUnsigned(magnitude, negative ? -min : max) > 0) {
      raise(INVALID);
      return negative ? min : max;
    }
    if (rest != 0) {
      raise(INEXACT);
    }
    return negative ? -magnitude : magnitude;
  }

  boolean isEqual(final Format format, final long a, final long b) {
    if (format.isNan(a) || format.isNan(b)) {
      if (format.isSignalingNan(a) || format.isSignalingNan(b)) {
        raise(INVALID);
      }
      return false;
    }
    return a == b || format.isZero(a) && format.isZero(b);
  }

  boolean isLess(final Format format, final long a, final long b) {
    return isOrdered(format, a, b) && order(format, a) < order(format, b);
  }

  boolean isLessOrEqual(final Format format, final long a, final long b) {
    return isOrdered(format, a, b) && order(format, a) <= order(format, b);
  }

  /** Even a quiet NaN is invalid here, unlike in a test for equality. */
  private boolean isOrdered(final Format format, final long a, final long b) {
    if (format.isNan(a) || format.isNan(b)) {
      raise(INVALID);
      return false;
    }
    return true;
  }

  /** An integer that compares like the number. */
  private static long order(final Format format, final long value) {
    return format.isNegative(value) ? -format.magnitude(value) : value;
  }

  long minimum(final Format format, final long a, final long b) {
    return select(format, a, b, false);
  }

  long maximum(final Format format, final long a, final long b) {
    return select(format, a, b, true);
  }

  /** Ignores one NaN, and takes -0 for less than +0. */
  private long select(final Format format, final long a, final long b, final boolean larger) {
    if (format.isSignalingNan(a) || format.isSignalingNan(b)) {
      raise(INVALID);
    }
    if (format.isNan(a)) {
      return format.isNan(b) ? format.nan() : b;
    }
    if (format.isNan(b)) {
      return a;
    }
    final long orderA = order(format, a);
    final long orderB = order(format, b);
    final boolean isSmaller = orderA != orderB ? orderA < orderB : format.isNegative(a);
    return isSmaller == larger ? b : a;
  }

  /** The one bit that FCLASS sets. */
  static long classify(final Format format, final long value) {
    if (format.isNan(value)) {
      return format.isSignalingNan(value) ? 1 << 8 : 1 << 9;
    }
    final int kind;
    if (format.isInfinite(value)) {
      kind = 3;
    } else if (format.magnitude(value) > format.fractionMask) {
      kind = 2;
    } else {
      kind = format.isZero(value) ? 0 : 1;
    }
    return format.isNegative(value) ? 1 << (3 - kind) : 1 << (4 + kind);
  }
}
