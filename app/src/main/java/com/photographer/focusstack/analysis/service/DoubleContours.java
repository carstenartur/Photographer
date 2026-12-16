package com.photographer.focusstack.analysis.service;

import java.util.BitSet;

/** Match two steps in the blend to a single, strong step on the reference canvas. */
final class DoubleContours {
    private DoubleContours() {}

    static int correct(int[] base, int[] blend, int width, int height) {
        var replace = new BitSet(blend.length);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int k = y * width + x;
                if (x + 6 < width) scan(base, blend, k, 1, replace);
                if (y + 6 < height) scan(base, blend, k, width, replace);
            }
        }
        for (int i = replace.nextSetBit(0); i >= 0; i = replace.nextSetBit(i + 1)) blend[i] = base[i];
        return replace.cardinality();
    }

    private static void scan(int[] base, int[] blend, int start, int stride, BitSet replace) {
        int left = luma(blend[start]);
        int first = luma(blend[start + stride]) - left;
        if (Math.abs(first) < 18 || Math.abs(luma(base[start]) - left) > 8) return;
        for (int d = 2; d <= 6; d++) {
            int k = start + d * stride;
            int right = luma(blend[k]);
            int second = right - left - first;
            if (Math.abs(second) <= 6) continue;
            if (d < 3 || Math.abs(second) < 18 || first * second <= 0
                    || Math.abs(luma(base[k]) - right) > 8) return;
            int contrast = right - left;
            int a = luma(base[start + stride]) - left;
            int b = right - luma(base[k - stride]);
            if (Math.max(a * contrast, b * contrast) < .85 * contrast * contrast) return;
            // Do not replace real intermediate structure in the reference.
            int expected = Math.abs(a) > Math.abs(b) ? right : left;
            for (int i = start + stride; i < k; i += stride) {
                if (Math.abs(luma(base[i]) - expected) > 10) return;
            }
            for (int i = start + stride; i < k; i += stride) replace.set(i);
            return;
        }
    }

    private static int luma(int p) {
        return (54 * (p >> 16 & 255) + 183 * (p >> 8 & 255) + 19 * (p & 255)) >>> 8;
    }
}
