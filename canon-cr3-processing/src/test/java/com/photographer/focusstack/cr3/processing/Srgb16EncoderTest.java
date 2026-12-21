package com.photographer.focusstack.cr3.processing;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;

import java.util.SplittableRandom;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Preserve the original continuous transfer and final rounding, especially at half codes. */
@Isolated("Temporarily replaces encoder seed entries to exercise the exception fallback")
class Srgb16EncoderTest {
    @Test
    void preservesClippingSpecialValuesAndTheTransferJoin() {
        for (double value : new double[]{Double.NEGATIVE_INFINITY, -1, -0.0, 0.0,
                Double.MIN_VALUE, Math.nextDown(0.0031308), 0.0031308, Math.nextUp(0.0031308),
                Math.nextDown(1.0), 1, 2, Double.POSITIVE_INFINITY, Double.NaN}) {
            assertSameCode(value);
        }
    }

    @Test
    void preservesEveryNativeFourteenAndSixteenBitInputAndContinuousValues() {
        for (int code = 0; code <= 65535; code++) {
            assertSameCode(code / 65535.0);
            if (code <= 16383) {
                assertSameCode(code / 16383.0);
            }
        }
        var random = new SplittableRandom(0x6b5db976af42L);
        for (int i = 0; i < 1_000_000; i++) {
            double value = random.nextDouble();
            assertSameCode(value);
            // Exposure values near black exercise the high-slope part of the transfer.
            assertSameCode(value * 0.01);
        }
    }

    @Test
    void preservesAdjacentDoublesAroundEveryOutputRoundingBoundary() {
        for (int code = 1; code <= 65535; code++) {
            double encoded = (code - 0.5) / 65535.0;
            double inverse = encoded <= 0.04045 ? encoded / 12.92
                    : Math.pow((encoded + 0.055) / 1.055, 2.4);
            assertSameCode(inverse);
            double below = inverse;
            double above = inverse;
            // The mathematical inverse is a guide; the reference includes Java's actual rounding.
            for (int step = 0; step < 96; step++) {
                below = Math.nextDown(below);
                above = Math.nextUp(above);
                assertSameCode(below);
                assertSameCode(above);
            }
        }
    }

    @Test
    void preservesBothSidesOfTheGuardAroundEveryReferenceTransition() {
        int[] offsets = {-33, -32, -31, -1, 0, 1, 31, 32, 33};
        long below = 0;
        for (int code = 1; code <= 65535; code++) {
            // Locate the transition from the forward transfer alone, independently of the inverse table.
            long above = Double.doubleToRawLongBits(1.0);
            while (above - below > 1) {
                long middle = below + (above - below) / 2;
                double encoded = SrgbConverter.linearToSrgb(Double.longBitsToDouble(middle));
                if (Math.round(65535.0 * encoded) < code) {
                    below = middle;
                } else {
                    above = middle;
                }
            }
            for (int offset : offsets) {
                assertSameCode(Double.longBitsToDouble(above + offset));
            }
            below = above;
        }
    }

    @Test
    void preservesBothSidesOfEveryDirectSeedBucketEdge() {
        for (int edge = 0; edge <= 294912; edge++) {
            double value = Double.longBitsToDouble(0x3f60000000000000L + ((long) edge << 37));
            assertSameCode(Math.nextDown(value));
            assertSameCode(value);
            assertSameCode(Math.nextUp(value));
        }
    }

    @Test
    void quantizedTransitionBinsMatchReference() throws Exception {
        int[] seeds = seeds();
        assertEquals(8 * 16384 + 32768, seeds.length);
        assertEquals((long) seeds.length * Integer.BYTES, Srgb16Encoder.TABLE_BYTES);
        long first = Double.doubleToRawLongBits(0x1.0p-9);
        for (int bucket = 0; bucket < seeds.length; bucket++) {
            int shift = bucket < 8 * 16384 ? 38 : 37;
            int transition = seeds[bucket] >>> 16;
            for (int bin = Math.max(0, transition - 2); bin <= Math.min(65535, transition + 2); bin++) {
                long start = first + ((long) bin << (shift - 16));
                assertSameCode(Double.longBitsToDouble(start));
                assertSameCode(Double.longBitsToDouble(start + (1L << (shift - 16)) - 1));
            }
            first += 1L << shift;
        }
        assertEquals(Double.doubleToRawLongBits(1.0), first);
    }

    private static int[] seeds() throws Exception {
        Class<?> table = Class.forName("com.photographer.focusstack.cr3.processing.Srgb16Encoder$Tables");
        var field = table.getDeclaredField("SEEDS");
        field.setAccessible(true);
        return (int[]) field.get(null);
    }

    @Test
    void preservesCodesInExceptionBuckets() throws Exception {
        int[] seeds = seeds();
        for (double value : new double[]{Math.nextUp(0.0031308), 0.37, 0.5, Math.nextDown(1.0)}) {
            int bucket = (int) ((Double.doubleToRawLongBits(value) - 0x3f60000000000000L) >>> 37);
            bucket = bucket < 262144 ? bucket / 2 : bucket - 131072;
            int original = seeds[bucket];
            try {
                seeds[bucket] = 0;
                assertSameCode(value);
            } finally {
                seeds[bucket] = original;
            }
        }
    }

    private static void assertSameCode(double linear) {
        int expected = (int) Math.round(65535.0 * SrgbConverter.linearToSrgb(Math.clamp(linear, 0.0, 1.0)));
        int actual = Srgb16Encoder.encode(linear) & 0xffff;
        if (expected != actual) {
            assertEquals(expected, actual, "linear=" + Double.toHexString(linear));
        }
    }
}
