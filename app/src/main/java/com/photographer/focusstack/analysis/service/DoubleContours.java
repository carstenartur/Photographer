package com.photographer.focusstack.analysis.service;

import java.util.BitSet;

/** Check split steps against the first frame and narrow echoes against aligned detail. */
final class DoubleContours {
    private DoubleContours() {}

    static int correct(int[] base, int[] blend, int width, int height) {
        return correct(base, null, blend, width, height);
    }

    private static final int RUN = 16;

    // Keep every run from a single aligned exposure. Never compare across a seam.
    static void keepSharpRuns(byte[] reference, int offset, int[] row, int left, int right) {
        for (int x = Math.ceilDiv(left, RUN) * RUN; x <= right; x += RUN) {
            int end = Math.min(row.length, x + RUN);
            if (end > right + 1) break;
            int candidate = 0, best = 0;
            for (int i = x + 1; i < end; i++) {
                int d = luma(row[i]) - luma(row[i - 1]);
                int previous = (reference[offset + i] & 255) - (reference[offset + i - 1] & 255);
                candidate += d * d;
                best += previous * previous;
            }
            if (candidate > best) {
                for (int i = x; i < end; i++) reference[offset + i] = (byte) luma(row[i]);
            }
        }
    }

    static int correct(int[] base, byte[] strokes, int[] blend, int width, int height) {
        var replace = new BitSet(blend.length);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int k = y * width + x;
                if (x + 6 < width) scan(base, blend, k, 1, replace);
                if (y + 6 < height) scan(base, blend, k, width, replace);
            }
        }
        for (int i = replace.nextSetBit(0); i >= 0; i = replace.nextSetBit(i + 1)) blend[i] = base[i];
        int count = replace.cardinality();
        if (strokes == null) return count;
        var halo = new BitSet(blend.length);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x + 4 < width; x++) {
                if (x % RUN + 4 >= RUN) continue;
                int k = y * width + x;
                shoulder(strokes, blend, k, 1, halo);
                shoulder(strokes, blend, k + 4, -1, halo);
            }
        }
        halo.andNot(replace);
        for (int i = halo.nextSetBit(0); i >= 0; i = halo.nextSetBit(i + 1)) {
            // Interpolate on the blend's colour scale. Copying a darker donor can
            // turn a bright artifact into a dark one.
            int a = blend[i - 1], b = blend[i + 1];
            blend[i] = (a & b) + (((a ^ b) & 0xfefefe) >>> 1);
        }
        return count + halo.cardinality();
    }

    // A small isolated peak beside a coincident rising edge. Keep genuine
    // adjacent strokes and reject a donor with a different edge position.
    private static void shoulder(byte[] source, int[] blend, int k, int step, BitSet halo) {
        int peak = k + step, valley = peak + step, edge = valley + step, tip = edge + step;
        int bright = luma(blend[peak]);
        if (bright - Math.max(luma(blend[k]), luma(blend[valley])) < 12
                || bright - (source[peak] & 255) < 15
                || luma(blend[tip]) - bright < 20) return;
        int low = (source[peak] & 255);
        if (Math.abs((source[k] & 255) - low) > 12 || Math.abs((source[valley] & 255) - low) > 12
                || (source[tip] & 255) - low < 50 || (source[edge] & 255) - (source[valley] & 255) < 15
                || luma(blend[edge]) - luma(blend[valley]) < 15
                || Math.abs((source[edge] & 255) - luma(blend[edge])) > 12
                || Math.abs((source[tip] & 255) - luma(blend[tip])) > 12) return;
        halo.set(peak);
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
