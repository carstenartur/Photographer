package com.photographer.focusstack.analysis.service;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;

/** Frozen e195c338 baseline. Only diagnostic accessors were added; no production dependency. */
final class LegacyFocusPlanes {
    private static final int SIDE = 12;
    private final int width, height, columns;
    private final int[] winners, sharp;
    private final double[] peak, runner;
    private int count;

    LegacyFocusPlanes(int width, int height) {
        this.width = width;
        this.height = height;
        columns = Math.ceilDiv(width, SIDE);
        int cells = columns * Math.ceilDiv(height, SIDE);
        winners = new int[cells];
        sharp = new int[width * height];
        peak = new double[cells];
        runner = new double[cells];
    }

    void add(BufferedImage image) {
        if (image.getWidth() != width || image.getHeight() != height) throw new IllegalArgumentException("Frame size changed");
        int[] rgb = image.getRGB(0, 0, width, height, null, 0, width);
        count++;
        for (int i = 0; i < winners.length; i++) {
            int x = i % columns * SIDE, y = i / columns * SIDE;
            int w = Math.min(SIDE, width - x), h = Math.min(SIDE, height - y);
            double score = 0;
            int n = 0;
            for (int j = Math.max(1, y); j < Math.min(y + h, height - 1); j++) {
                for (int u = Math.max(1, x); u < Math.min(x + w, width - 1); u++) {
                    int k = j * width + u;
                    int mid = 2 * grey(rgb[k]);
                    score += Math.abs(mid - grey(rgb[k - 1]) - grey(rgb[k + 1]))
                            + Math.abs(mid - grey(rgb[k - width]) - grey(rgb[k + width]));
                    n++;
                }
            }
            score /= Math.max(1, n);
            if (count == 1 || score > peak[i]) {
                runner[i] = peak[i];
                peak[i] = score;
                winners[i] = count;
                for (int j = y; j < y + h; j++) System.arraycopy(rgb, j * width + x, sharp, j * width + x, w);
            } else runner[i] = Math.max(runner[i], score);
        }
    }

    private static int grey(int p) {
        return (54 * (p >> 16 & 255) + 183 * (p >> 8 & 255) + 19 * (p & 255)) >>> 8;
    }

    private double confidence(int i) {
        return peak[i] < 6 ? 0 : (peak[i] - runner[i]) / peak[i];
    }

    BufferedImage render(SeriesProcessor.Mode mode, int plane) {
        if (plane < 1 || plane > count) throw new IllegalArgumentException("Choose a plane in the series");
        var result = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        var pixels = ((DataBufferInt) result.getRaster().getDataBuffer()).getData();
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int i = y / SIDE * columns + x / SIDE;
                double confidence = confidence(i);
                int k = y * width + x;
                pixels[k] = switch (mode) {
                    case DEPTH -> confidence < .1 ? 0 : (1 + 254 * (winners[i] - 1) / (count - 1)) * 0x10101;
                    case CONFIDENCE -> (int) Math.round(255 * confidence) * 0x10101;
                    case REFOCUS -> confidence < .1 || winners[i] == plane ? sharp[k]
                            : blur(x, y, Math.min(5, 1 + Math.abs(winners[i] - plane)));
                    case BURST -> throw new IllegalArgumentException("Burst requires fixed focus");
                };
            }
        }
        return result;
    }

    private int blur(int x, int y, int radius) {
        int red = 0, green = 0, blue = 0;
        int n = 0;
        for (int j = Math.max(0, y - radius); j <= Math.min(height - 1, y + radius); j++) {
            for (int i = Math.max(0, x - radius); i <= Math.min(width - 1, x + radius); i++) {
                int pixel = sharp[j * width + i];
                red += pixel >> 16 & 255;
                green += pixel >> 8 & 255;
                blue += pixel & 255;
                n++;
            }
        }
        return ((red + n / 2) / n) << 16 | ((green + n / 2) / n) << 8 | ((blue + n / 2) / n);
    }

    float[] depthValues() {
        var values = new float[width * height];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) values[y * width + x] = winners[y / SIDE * columns + x / SIDE];
        }
        return values;
    }

    float[] confidenceValues() {
        var values = new float[width * height];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) values[y * width + x] = (float) confidence(y / SIDE * columns + x / SIDE);
        }
        return values;
    }

    BufferedImage sharpImage() {
        var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, width, height, sharp, 0, width);
        return image;
    }

    static long workingBytes(int width, int height) {
        // Sharp raster, transient converted input and rendered raster; cell winner and two doubles.
        return 12L * width * height + 20L * Math.ceilDiv(width, SIDE) * Math.ceilDiv(height, SIDE);
    }
}
