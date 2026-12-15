package com.photographer.focusstack.analysis.service;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.util.Arrays;

/**
 * Blends aligned sRGB samples according to nearby edge support. Two parallel differences
 * must both have contrast. The one-pixel span preserves thin lines, the three-pixel
 * span also responds to wider transitions. All three channels share the same weight.
 * The rolling window uses the same amount of storage for two frames and a thousand.
 */
final class RegionalFocusFusion implements FocusFusion.Accumulator {
    private static final int RADIUS = 5;
    private static final int WINDOW = 2 * RADIUS;

    private final int width;
    private final int height;
    private final float[] red, green, blue, weights;
    private final int[][] lines;
    private final int[][] history;
    private final int[] columns;
    private final int[][] colors;

    RegionalFocusFusion(BufferedImage image) {
        width = image.getWidth();
        height = image.getHeight();
        int size = Math.multiplyExact(width, height);
        red = new float[size];
        green = new float[size];
        blue = new float[size];
        weights = new float[size];
        lines = new int[4][width];
        history = new int[WINDOW][width];
        columns = new int[width];
        colors = new int[RADIUS + 2][width];
    }

    @Override
    public BufferedImage image() {
        var output = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        var pixels = ((DataBufferInt) output.getRaster().getDataBuffer()).getData();
        for (int i = 0; i < pixels.length; i++) {
            pixels[i] = Math.round(red[i] / weights[i]) << 16 | Math.round(green[i] / weights[i]) << 8
                    | Math.round(blue[i] / weights[i]);
        }
        return output;
    }

    static long rowBytes(int width) {
        return (long) width * (WINDOW + 4 + 1 + RADIUS + 2) * Integer.BYTES;
    }

    @Override
    public void add(BufferedImage frame) {
        if (frame.getWidth() != width || frame.getHeight() != height) {
            throw new IllegalArgumentException("All frames must have identical dimensions");
        }
        Arrays.fill(columns, 0);
        load(frame, 0);
        if (height > 1) {
            load(frame, 1);
        }
        // Scores live between pixel centres. Pixel y uses edges y-R through y+R-1, clipped to the image.
        for (int edge = 0; edge < height - 1 + RADIUS; edge++) {
            int[] expired = history[edge % WINDOW];
            if (edge >= WINDOW) {
                for (int x = 0; x < width; x++) {
                    columns[x] -= expired[x];
                }
            }
            if (edge < height - 1) {
                if (edge + 2 < height) {
                    load(frame, edge + 2);
                }
                scoreRow(edge, expired);
            }
            int y = edge - RADIUS + 1;
            if (y >= 0) {
                blend(y);
            }
        }
    }

    private void load(BufferedImage frame, int y) {
        // The newest loaded row is RADIUS + 1 rows ahead of the one being blended.
        int[] rgb = colors[y % colors.length];
        // The CR3 developer produces packed sRGB. Raster reads also handle subimage offsets.
        if (frame.getClass() == BufferedImage.class && frame.getType() == BufferedImage.TYPE_INT_RGB
                && frame.getColorModel().getColorSpace().isCS_sRGB()) {
            frame.getRaster().getDataElements(0, y, width, 1, rgb);
        } else {
            frame.getRGB(0, y, width, 1, rgb, 0, width);
        }
        int[] row = lines[y % 4];
        for (int i = 0; i < width; i++) {
            int v = rgb[i];
            row[i] = (54 * (v >> 16 & 255) + 183 * (v >> 8 & 255) + 19 * (v & 255) + 128) >> 8;
        }
    }

    private void scoreRow(int y, int[] row) {
        int[] a = lines[y % 4], b = lines[(y + 1) % 4];
        int[] top = lines[Math.max(0, y - 1) % 4], bottom = lines[Math.min(height - 1, y + 2) % 4];
        for (int x = 0; x < width - 1; x++) {
            int left = Math.max(0, x - 1), right = Math.min(width - 1, x + 2);
            int score = supported(a[x] - a[x + 1], b[x] - b[x + 1])
                    + supported(a[x] - b[x], a[x + 1] - b[x + 1])
                    + supported(a[left] - a[right], b[left] - b[right])
                    + supported(top[x] - bottom[x], top[x + 1] - bottom[x + 1]);
            row[x] = score;
            columns[x] += score;
        }
    }

    // One hot pixel cannot support either parallel pair. Absolute values retain alternating lines.
    private static int supported(int a, int b) {
        int contrast = Math.min(Math.abs(a), Math.abs(b));
        return contrast * contrast;
    }

    private void blend(int y) {
        int[] rgb = colors[y % colors.length];
        int sum = 0;
        for (int i = 0; i < Math.min(RADIUS, width); i++) {
            sum += columns[i];
        }
        for (int x = 0, p = y * width; x < width; x++, p++) {
            // The floor gives flat exposures equal, positive weights. The eighth power
            // favours the sharpest exposures without switching abruptly at a tie.
            // sum <= WINDOW² * 4 * 255², so rescaling bounds v below 400.
            float v = (sum + 256) * (1f / 65536);
            float v2 = v * v;
            float v4 = v2 * v2;
            float w = v4 * v4;
            int pixel = rgb[x];
            red[p] += w * (pixel >> 16 & 255);
            green[p] += w * (pixel >> 8 & 255);
            blue[p] += w * (pixel & 255);
            weights[p] += w;
            if (x >= RADIUS) {
                sum -= columns[x - RADIUS];
            }
            if (x + RADIUS < width) {
                sum += columns[x + RADIUS];
            }
        }
    }
}
