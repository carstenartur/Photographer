package com.photographer.focusstack.analysis.service;

import java.awt.image.BufferedImage;

/** Streaming RGB Laplacian pyramid. Keep the strongest absolute luma band coefficient at each scale. */
final class FocusPyramid {
    private static final int BANDS = 3;
    private final float[][] bands = new float[BANDS][];
    private final float[][] weights = new float[BANDS][];
    private final int[] widths = new int[BANDS + 1];
    private final int[] heights = new int[BANDS + 1];
    private final float[] base;
    private int count;

    FocusPyramid(int width, int height) {
        for (int i = 0; i <= BANDS; i++) {
            widths[i] = width;
            heights[i] = height;
            if (i < BANDS) {
                bands[i] = new float[3 * width * height];
                weights[i] = new float[width * height];
                width = Math.ceilDiv(width, 2);
                height = Math.ceilDiv(height, 2);
            }
        }
        base = new float[3 * width * height];
    }

    void add(BufferedImage image) {
        int w = widths[0], h = heights[0];
        float[] fine = new float[3 * w * h];
        int[] rgb = image.getRGB(0, 0, w, h, null, 0, w);
        for (int i = 0; i < rgb.length; i++) {
            for (int c = 0; c < 3; c++) fine[3 * i + c] = rgb[i] >> (16 - 8 * c) & 255;
        }
        for (int level = 0; level < BANDS; level++) {
            float[] low = reduce(fine, widths[level], heights[level]);
            float[] smooth = expand(low, widths[level], heights[level]);
            for (int i = 0; i < fine.length; i += 3) {
                float r = fine[i] - smooth[i], g = fine[i + 1] - smooth[i + 1], b = fine[i + 2] - smooth[i + 2];
                float weight = Math.abs(.2126f * r + .7152f * g + .0722f * b);
                if (count == 0 || weight > weights[level][i / 3]) {
                    bands[level][i] = r;
                    bands[level][i + 1] = g;
                    bands[level][i + 2] = b;
                    weights[level][i / 3] = weight;
                }
            }
            fine = low;
        }
        count++;
        for (int i = 0; i < base.length; i++) base[i] += (fine[i] - base[i]) / count;
    }

    BufferedImage image() {
        float[] fine = base;
        for (int level = BANDS - 1; level >= 0; level--) {
            fine = expand(fine, widths[level], heights[level]);
            for (int i = 0; i < fine.length; i++) fine[i] += bands[level][i];
        }
        var image = new BufferedImage(widths[0], heights[0], BufferedImage.TYPE_INT_RGB);
        for (int i = 0; i < fine.length; i += 3) {
            int rgb = 0;
            for (int c = 0; c < 3; c++) rgb = (rgb << 8) | Math.clamp(Math.round(fine[i + c]), 0, 255);
            image.setRGB(i / 3 % widths[0], i / 3 / widths[0], rgb);
        }
        return image;
    }

    // Separable [1 2 1]/4 anti-alias filter with edge extension, then sample even coordinates.
    private static float[] reduce(float[] a, int w, int h) {
        int width = Math.ceilDiv(w, 2);
        float[] mid = new float[3 * width * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x += 2) {
                int i = 3 * (y * w + x), j = 3 * (y * width + x / 2);
                for (int c = 0; c < 3; c++) {
                    mid[j + c] = (a[i + c - (x == 0 ? 0 : 3)] + 2 * a[i + c]
                            + a[i + c + (x + 1 == w ? 0 : 3)]) / 4;
                }
            }
        }
        float[] out = new float[3 * width * Math.ceilDiv(h, 2)];
        for (int y = 0; y < h; y += 2) {
            int up = 3 * width * Math.max(0, y - 1), down = 3 * width * Math.min(y + 1, h - 1);
            for (int j = 0; j < 3 * width; j++) {
                out[3 * width * (y / 2) + j] = (mid[up + j] + 2 * mid[3 * width * y + j] + mid[down + j]) / 4;
            }
        }
        return out;
    }

    private static float[] expand(float[] a, int w, int h) {
        float[] out = new float[3 * w * h];
        int width = Math.ceilDiv(w, 2);
        for (int y = 0; y < h; y++) {
            int step = y % 2 == 1 && y + 1 < h ? 3 * width : 0;
            for (int x = 0; x < w; x++) {
                int i = 3 * ((y / 2) * width + x / 2), j = 3 * (y * w + x);
                int right = x % 2 == 1 && x + 1 < w ? 3 : 0;
                for (int c = 0; c < 3; c++) {
                    out[j + c] = (a[i + c] + a[i + c + right] + a[i + c + step] + a[i + c + right + step]) / 4;
                }
            }
        }
        return out;
    }
}
