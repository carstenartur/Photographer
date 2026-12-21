package com.photographer.focusstack.cr3.processing;

/** Final sRGB quantization without a power evaluation for every channel. */
final class Srgb16Encoder {
    // From 2^-9 to 0.5 use 14 mantissa bits. Only the last exponent
    // needs 15 to keep adjacent transitions in separate buckets.
    private static final int COARSE_COUNT = 8 * 16384;
    private static final int SEED_COUNT = COARSE_COUNT + 32768;
    private static final int BUCKET_SHIFT = 37;
    private static final long BASE_BITS = 0x3f60000000000000L; // 2^-9
    private static final int MAX_CODE = 65535;
    static final long TABLE_BYTES = (long) SEED_COUNT * Integer.BYTES;
    // For p = x^(1.0/2.4), pow's one-ulp error and the three rounded operations
    // bound each forward error by 2.51 * 2^-52 * 1.055 * p * MAX_CODE.
    // Two allowed evaluations can move a boundary by less than 27 input ulps,
    // including the first representable input (inverse condition number < 2.4).
    // Use 32 and the original
    // expression there, including any interpreter/JIT implementation variation.
    private static final int BOUNDARY_GUARD_ULPS = 32;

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

        long bits = Double.doubleToRawLongBits(linear);
        int fine = (int) ((bits - BASE_BITS) >>> BUCKET_SHIFT);
        int narrow = fine >>> 18; // 1 for [0.5, 1), otherwise 0
        int bucket = (fine >>> (1 - narrow)) - narrow * COARSE_COUNT;
        int entry = Tables.SEEDS[bucket];
        int fraction = (int) (bits >>> (BUCKET_SHIFT + 1 - 16 - narrow)) & MAX_CODE;
        int distance = (entry >>> 16) - fraction;
        // A 16-bit fraction spans at least 2^21 input ulps. Re-evaluate the
        // transition bin and its two neighbours, including the 32-ulp guard.
        if (entry == 0 || Math.abs(distance) <= 1) return (short) referenceCode(linear);
        return (short) (entry + (distance >>> 31));
    }

    private static int referenceCode(double linear) {
        return (int) Math.round(MAX_CODE * SrgbConverter.linearToSrgb(linear));
    }

    /** Built only for sRGB output; linear development allocates neither table. */
    private static final class Tables {
        // A single load yields both the code and the next transition.
        private static final int[] SEEDS = new int[SEED_COUNT];

        static {
            int code = 0;
            long previous = 0, next = boundary(1), following = boundary(2);
            long first = BASE_BITS;
            for (int bucket = 0; bucket < SEED_COUNT; bucket++) {
                int shift = bucket < COARSE_COUNT ? BUCKET_SHIFT + 1 : BUCKET_SHIFT;
                long end = first + (1L << shift);
                while (code < MAX_CODE && next <= first) {
                    code++;
                    previous = next;
                    next = following;
                    following = code + 2 <= MAX_CODE ? boundary(code + 2) : Long.MAX_VALUE;
                }
                // Certify both outer transitions. Zero means the whole bucket
                // must use the original transfer. Clamp transitions beyond the
                // bucket to the last bin, which uses the same guarded fallback.
                if (code > 0 && first > previous + BOUNDARY_GUARD_ULPS
                        && end <= following - BOUNDARY_GUARD_ULPS) {
                    int threshold = (int) Math.min(MAX_CODE, (next - first) >>> (shift - 16));
                    SEEDS[bucket] = (threshold << 16) | code;
                }
                first = end;
            }
        }

        private static long boundary(int code) {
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
