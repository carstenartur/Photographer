package com.photographer.focusstack.cr3.processing;

/** Final sRGB quantization without a power evaluation for every channel. */
final class Srgb16Encoder {
    // Bias moves the entire transfer to five full binary exponents plus 1/32
    // of the next. Each bucket holds its initial code and a fractional cutoff.
    private static final double BIAS = 0x1p-5;
    private static final long BASE_BITS = 0x3fa0000000000000L;
    private static final int SEED_COUNT = 5 * 32768 + 1024;
    private static final int BUCKET_SHIFT = 37;
    private static final int MAX_CODE = 65535;
    static final long TABLE_BYTES = (long) SEED_COUNT * Integer.BYTES;

    private Srgb16Encoder() {}

    static short encode(double linear) {
        if (!(linear > 0.0)) { // Also preserves Math.round(NaN) == 0.
            return 0;
        }
        if (linear >= 1.0) {
            return (short) MAX_CODE;
        }
        if (linear <= 0.0031308) {
            return (short) referenceCode(linear);
        }

        long bits = Double.doubleToRawLongBits(linear + BIAS) - BASE_BITS;
        int bucket = (int) (bits >>> BUCKET_SHIFT);
        if (bucket >= SEED_COUNT) return (short) MAX_CODE;
        int entry = Tables.SEEDS[bucket];
        int fraction = (int) (bits >>> (BUCKET_SHIFT - 16)) & 0xffff;
        int distance = (entry & 0xffff) - fraction;
        // The cutoff bin and its neighbors cover both rounding of the bias
        // and the forward transfer's uncertainty near half codes.
        if (entry == 0 || Math.abs(distance) <= 1) return (short) referenceCode(linear);
        return (short) ((entry >>> 16) + (distance >>> 31));
    }

    private static int referenceCode(double linear) {
        return (int) Math.round(MAX_CODE * SrgbConverter.linearToSrgb(linear));
    }

    /** Built only for sRGB output; linear development allocates neither table. */
    private static final class Tables {
        private static final int[] SEEDS = new int[SEED_COUNT];

        static {
            int code = 0;
            long previous = BASE_BITS, next = boundary(1);
            for (int bucket = 0; bucket < SEED_COUNT; bucket++) {
                long first = BASE_BITS + ((long) bucket << BUCKET_SHIFT);
                long end = first + (1L << BUCKET_SHIFT);
                while (next <= first) {
                    previous = next;
                    code++;
                    next = code == MAX_CODE ? Long.MAX_VALUE : boundary(code + 1);
                }
                // Omit ambiguous edges and any bucket spanning multiple transitions.
                // 128 biased ulps cover the former 32-ulp guard and addition rounding.
                if (code == 0 || first - previous <= 128) continue;
                if (next < end + 128 && code < MAX_CODE - 1 && boundary(code + 2) < end + 128) continue;
                int cut = next >= end ? 65535 : (int) ((next - first) >>> (BUCKET_SHIFT - 16));
                SEEDS[bucket] = (code << 16) | cut;
            }
        }

        private static long boundary(int code) {
            return Double.doubleToRawLongBits(Double.longBitsToDouble(transition(code)) + BIAS);
        }

        private static long transition(int code) {
            double encoded = (code - 0.5) / MAX_CODE;
            double linear = encoded <= 0.04045 ? encoded / 12.92
                    : Math.pow((encoded + 0.055) / 1.055, 2.4);
            // Find the first representable input assigned to this code by the
            // original expression, rather than trusting an inverse's rounding.
            for (int step = 0; step < 64; step++) {
                if (referenceCode(linear) < code) {
                    linear = Math.nextUp(linear);
                } else if (referenceCode(Math.nextDown(linear)) >= code) {
                    linear = Math.nextDown(linear);
                } else {
                    return Double.doubleToRawLongBits(linear);
                }
            }
            // A different inverse implementation can only affect startup cost.
            // Bound that cost with a lower-bound search over positive doubles.
            long below = 0;
            long above = Double.doubleToRawLongBits(1.0);
            while (above - below > 1) {
                long middle = below + (above - below) / 2;
                if (referenceCode(Double.longBitsToDouble(middle)) < code) {
                    below = middle;
                } else {
                    above = middle;
                }
            }
            return above;
        }
    }
}
