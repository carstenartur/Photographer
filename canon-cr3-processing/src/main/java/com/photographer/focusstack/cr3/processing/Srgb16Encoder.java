package com.photographer.focusstack.cr3.processing;

/** Final sRGB quantization without a power evaluation for every channel. */
final class Srgb16Encoder {
    // Fifteen leading mantissa bits in each exponent range from 2^-9 through 1.
    // Use another 16 bits for the transition within a bucket. Resolve ties exactly.
    private static final int BUCKET_COUNT = 9 * 32768;
    private static final int BUCKET_SHIFT = 37;
    private static final long BASE_BITS = 0x3f60000000000000L; // 2^-9.
    private static final long BUCKET_BITS = 1L << BUCKET_SHIFT;
    private static final int MAX_CODE = 65535;
    // A constant expression lets memory planning reserve first-use tables without initializing them.
    static final long TABLE_BYTES = (long) BUCKET_COUNT * Integer.BYTES;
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
        int bucket = (int) ((bits - BASE_BITS) >>> BUCKET_SHIFT);
        int entry = Tables.TRANSITIONS[bucket];
        // A carry into the upper half selects the next code. The exact
        // threshold cell and uncertified buckets use the reference expression.
        int sum = entry + ((int) (bits >>> (BUCKET_SHIFT - 16)) & 0xffff);
        if ((short) sum == -1 || entry == 0) return (short) referenceCode(linear);
        return (short) (sum >>> 16);
    }

    private static int referenceCode(double linear) {
        return (int) Math.round(MAX_CODE * SrgbConverter.linearToSrgb(linear));
    }

    /** Built only for sRGB output; linear development allocates neither table. */
    private static final class Tables {
        // High half: initial output code. Low half: complement of the cell containing the next
        // transition. The sentinel 65535 also handles transitions beyond the bucket.
        private static final int[] TRANSITIONS = new int[BUCKET_COUNT];

        static {
            int code = 0;
            long previous = 0, next = boundary(1), following = boundary(2);
            for (int bucket = 0; bucket < BUCKET_COUNT; bucket++) {
                long first = BASE_BITS + ((long) bucket << BUCKET_SHIFT);
                long end = first + BUCKET_BITS;
                while (next <= first) {
                    previous = next;
                    next = following;
                    code++;
                    following = code + 2 <= MAX_CODE ? boundary(code + 2) : Long.MAX_VALUE;
                }
                // Outside these guards at most one transition matters. If its
                // rounding interval crosses a cell edge, fall back for this bucket.
                if (first <= previous + BOUNDARY_GUARD_ULPS || end > following - BOUNDARY_GUARD_ULPS) continue;
                long offset = next - first;
                long low = (offset - BOUNDARY_GUARD_ULPS) >> (BUCKET_SHIFT - 16);
                long high = (offset + BOUNDARY_GUARD_ULPS) >> (BUCKET_SHIFT - 16);
                if (low == high || low >= 65535) {
                    TRANSITIONS[bucket] = (code << 16) | (65535 - (int) Math.min(low, 65535));
                }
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
