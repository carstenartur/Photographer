package com.photographer.focusstack.analysis.service;

import java.util.Arrays;

/**
 * Small residual translations for a stationary macro subject with sparse texture.
 * Each grid point keeps its first usable high-pass patch in original coordinates.
 * Matches never propagate from frame to frame. Empty grid points constrain the
 * interpolated motion to zero, including the boundary of the canvas.
 */
final class LocalFocusRegistration {
    private static final int PITCH = 64;
    private static final int SIDE = 16;
    private static final int SAMPLES = SIDE * SIDE;
    private static final int SEARCH = 6;
    private static final int STRIDE = 2 * SEARCH + 1;
    private static final int TILE = (SIDE - 1) * 2 + STRIDE;
    private static final int CENTRE = STRIDE * STRIDE / 2;
    private static final int ANCHOR_POWER = SAMPLES * 6 * 6;
    private static final int MIN_POWER = SAMPLES * 4 * 4;
    private final int width, height, columns, rows;
    private final short[] anchors;
    private final int[] energy;
    private final float[] dx, dy;
    private final short[] patch = new short[SAMPLES];
    private final double[] scores = new double[STRIDE * STRIDE];
    private final short[] tile = new short[TILE * TILE];

    LocalFocusRegistration(int width, int height) {
        this.width = width / 2;
        this.height = height;
        columns = width / PITCH + 1;
        rows = height / PITCH + 1;
        int n = Math.max(0, columns - 2) * Math.max(0, rows - 2);
        anchors = new short[n * SAMPLES];
        energy = new int[n];
        dx = new float[columns * rows];
        dy = new float[columns * rows];
    }

    boolean estimate(byte[] half) {
        Arrays.fill(dx, 0);
        Arrays.fill(dy, 0);
        boolean active = false;
        int node = 0;
        for (int gy = 1; gy < rows - 1; gy++) {
            for (int gx = 1; gx < columns - 1; gx++, node++) {
                int start = (gy * (PITCH / 2) - SIDE) * width + gx * (PITCH / 2) - SIDE;
                int power = read(half, start);
                if (power < MIN_POWER) continue;
                if (energy[node] == 0) {
                    if (power >= ANCHOR_POWER) {
                        System.arraycopy(patch, 0, anchors, node * SAMPLES, SAMPLES);
                        energy[node] = power;
                    }
                    continue;
                }
                int grid = gy * columns + gx;
                scores[CENTRE] = correlation(node, power);
                if (scores[CENTRE] < 0.95 && match(half, start, node, grid)) active = true;
            }
        }
        return active;
    }

    // One sample per 4 x 4 native pixels. The wide Laplacian suppresses brightness ramps.
    private int read(byte[] grey, int start) {
        int power = 0, i = 0;
        for (int y = 0; y < SIDE; y++) {
            int p = start + 2 * y * width;
            for (int x = 0; x < SIDE; x++, p += 2) {
                int v = highPass(grey, p);
                patch[i++] = (short) v;
                power += v * v;
            }
        }
        return power;
    }

    private short highPass(byte[] grey, int p) {
        return (short) ((4 * box(grey, p) - box(grey, p - 4) - box(grey, p + 4)
                - box(grey, p - 4 * width) - box(grey, p + 4 * width)) / 4);
    }

    private int box(byte[] g, int i) {
        return (g[i] & 255) + (g[i + 1] & 255) + (g[i + width] & 255) + (g[i + width + 1] & 255);
    }

    private double correlation(int node, int power) {
        int dot = 0;
        for (int i = 0; i < SAMPLES; i++) dot += patch[i] * anchors[node * SAMPLES + i];
        return dot / Math.sqrt((double) power * energy[node]);
    }

    private boolean match(byte[] grey, int start, int node, int grid) {
        // Reuse the overlapping filter taps across the 169 candidate displacements.
        for (int y = 0; y < TILE; y++) {
            int p = start + (y - SEARCH) * width - SEARCH;
            for (int x = 0; x < TILE; x++) tile[y * TILE + x] = highPass(grey, p + x);
        }
        int best = CENTRE;
        for (int i = 0; i < scores.length; i++) {
            if (i == CENTRE) continue;
            int first = i / STRIDE * TILE + i % STRIDE;
            int dot = 0, power = 0, ref = node * SAMPLES;
            for (int y = 0; y < SIDE; y++) {
                int p = first + 2 * y * TILE;
                for (int x = 0; x < SIDE; x++) {
                    int value = tile[p + 2 * x];
                    dot += value * anchors[ref++];
                    power += value * value;
                }
            }
            scores[i] = power < MIN_POWER ? -1 : dot / Math.sqrt((double) power * energy[node]);
            if (scores[i] > scores[best]) best = i;
        }
        int bx = best % STRIDE, by = best / STRIDE;
        // Reject peaks at the search limit, unconvincing gains and repeated patterns.
        if (bx == 0 || by == 0 || bx == STRIDE - 1 || by == STRIDE - 1
                || scores[best] < 0.70 || scores[best] < scores[CENTRE] + 0.06) return false;
        for (int i = 0; i < scores.length; i++) {
            if ((Math.abs(i % STRIDE - bx) > 1 || Math.abs(i / STRIDE - by) > 1)
                    && scores[i] > scores[best] - 0.08) return false;
        }
        dx[grid] = 2 * (bx - SEARCH + offset(best, 1));
        dy[grid] = 2 * (by - SEARCH + offset(best, STRIDE));
        return true;
    }

    private float offset(int i, int stride) {
        double left = scores[i - stride], right = scores[i + stride];
        double curvature = left + right - 2 * scores[i];
        return curvature < 0 ? (float) ((left - right) / (2 * curvature)) : 0;
    }

    void correct(int[] rgb, int[] row, int y) {
        if (y == 0 || y == height - 1 || y >= (rows - 1) * PITCH) return;
        int start = y / PITCH * columns;
        float fy = (float) (y % PITCH) / PITCH;
        float ax = 0, ay = 0;
        for (int col = 1; col < columns; col++) {
            int i = start + col;
            float bx = dx[i] + fy * (dx[i + columns] - dx[i]);
            float by = dy[i] + fy * (dy[i + columns] - dy[i]);
            if (ax != 0 || ay != 0 || bx != 0 || by != 0) {
                for (int j = 0; j < PITCH; j++) {
                    int x = (col - 1) * PITCH + j;
                    if (x == 0 || x == row.length - 1) continue;
                    float fx = (float) j / PITCH;
                    // The shift tapers to zero at outer nodes. Keep the final border fixed
                    // even when a dimension is an exact multiple of the grid spacing.
                    double u = x + (double) ax + fx * (bx - ax);
                    double v = y + (double) ay + fx * (by - ay);
                    int left = Math.min((int) u, row.length - 2);
                    int top = Math.min((int) v, height - 2);
                    row[x] = FocusRegistration.sample(rgb, row.length, top * row.length + left,
                            (int) Math.round((u - left) * 256), (int) Math.round((v - top) * 256));
                }
            }
            ax = bx;
            ay = by;
        }
    }
}
