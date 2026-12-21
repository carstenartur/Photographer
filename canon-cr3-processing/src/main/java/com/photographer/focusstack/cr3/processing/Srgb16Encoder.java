package com.photographer.focusstack.cr3.processing;

/** Quantize to sRGB using a bounded secant approximation only when rounding is unambiguous. */
final class Srgb16Encoder {
    // All nonlinear inputs below 1 have binary exponents -9 through -1.
    private static final long BASE = 0x3f60000000000000L; // 2^-9
    private static final int INDEX_BITS = 11;
    private static final int SHIFT = 52 - INDEX_BITS;
    private static final int COUNT = 9 << INDEX_BITS;
    private static final int FRACTION_BITS = 20;
    private static final long FRACTION_MASK = (1L << FRACTION_BITS) - 1;
    private static final int MAX_CODE = 65535;
    static final long TABLE_BYTES = (long) COUNT * Long.BYTES;

    // For f(x) = 65535*(1.055*x^p - .055), p=1/2.4, a segment [a,a+h]
    // has h/a <= 2^-11. The secant error is at most |f''(a)|*h*h/8,
    // or 65535*1.055*p*(1-p)*2^-22/8 < 33 units of 2^-16 code.
    // The segment rise is under 15 codes, so truncating its fraction to
    // 20 bits costs < 1 unit. Endpoint rounding and integer truncation
    // cost at most 1.5 more. The remaining margin covers double rounding
    // and Math.pow variation (far below one unit). Use the exact reference
    // whenever the estimate could cross an integer after adding 0.5.
    private static final int GUARD = 40;

    private Srgb16Encoder() {}

    static short encode(double linear) {
        if (!(linear > 0)) return 0;
        if (linear >= 1) return (short) MAX_CODE;
        if (linear <= 0.0031308) return reference(linear);

        long offset = Double.doubleToRawLongBits(linear) - BASE;
        long segment = Tables.SEGMENTS[(int) (offset >>> SHIFT)];
        long fraction = (offset >>> (SHIFT - FRACTION_BITS)) & FRACTION_MASK;
        // Low word is the unsigned Q16 intercept including the rounding
        // offset. High word is the Q16 rise. Their sum fits unsigned int.
        int code = (int) segment + (int) (((segment >>> 32) * fraction) >>> FRACTION_BITS);
        // Sign-extending the low word gives the distance to the nearest integer.
        if (Math.abs((int) (short) code) <= GUARD) return reference(linear);
        return (short) (code >>> 16);
    }

    private static short reference(double linear) {
        return (short) Math.round(MAX_CODE * SrgbConverter.linearToSrgb(linear));
    }

    private static final class Tables {
        static final long[] SEGMENTS = new long[COUNT];

        static {
            long left = point(0);
            for (int i = 0; i < COUNT; i++) {
                long right = point(i + 1);
                SEGMENTS[i] = left | ((right - left) << 32);
                left = right;
            }
        }

        private static long point(int index) {
            double x = Double.longBitsToDouble(BASE + ((long) index << SHIFT));
            // Extend the power branch through the segment containing the join.
            // Values on the linear side always take the reference path.
            double encoded = 1.055 * Math.pow(x, 1.0 / 2.4) - 0.055;
            return Math.round((MAX_CODE * encoded + 0.5) * 65536);
        }
    }
}
