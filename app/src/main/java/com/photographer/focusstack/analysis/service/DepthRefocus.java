package com.photographer.focusstack.analysis.service;

import java.awt.Transparency;
import java.awt.color.ColorSpace;
import java.awt.image.BufferedImage;
import java.awt.image.ComponentColorModel;
import java.awt.image.DataBuffer;
import java.awt.image.DataBufferUShort;
import java.awt.image.Raster;

/**
 * Bounded, surface-aware defocus of developed sRGB16 samples on an aligned canvas.
 * Plane distances are relative capture positions, not calibrated optical distances.
 * Normalized gathering prevents colour leaking across separate estimated surfaces;
 * it cannot recover a hidden background or simulate foreground occlusion and bokeh.
 */
final class DepthRefocus {
    static final float MIN_CONFIDENCE = 0.1f;
    private static final float FULL_CONFIDENCE = 0.5f;
    private static final double SIGMA_PER_PLANE = 0.85;
    private static final double MAX_SIGMA = 3.2;
    private static final int MAX_RADIUS = 8;
    private static final int KERNEL_SIDE = 2 * MAX_RADIUS + 1;
    private static final int KERNEL_STEPS = 32;
    private static final float[] LINEAR = linearTable();
    private static final float[][] KERNELS = kernels();

    private DepthRefocus() {}

    /**
     * Keeps the input arrays unchanged. RGB is interleaved, unsigned 16-bit sRGB.
     * Unknown, invalid and low-confidence estimates retain the selected sharp sample.
     * The selected plane and all valid depth samples use one-based capture indices.
     */
    static BufferedImage render(int width, int height, short[] rgb, float[] depth,
                                float[] confidence, int selectedPlane, int planeCount) {
        int pixels = pixelCount(width, height);
        int samples = Math.multiplyExact(pixels, 3);
        if (rgb == null || depth == null || confidence == null || rgb.length != samples
                || depth.length != pixels || confidence.length != pixels) {
            throw new IllegalArgumentException("RGB and depth arrays must match the canvas");
        }
        if (planeCount < 1 || selectedPlane < 1 || selectedPlane > planeCount) {
            throw new IllegalArgumentException("Choose a plane in the series");
        }
        short[] output = new short[samples];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int p = y * width + x;
                double distance = Math.abs(depth[p] - selectedPlane);
                if (!known(depth[p], confidence[p], planeCount) || distance == 0
                        || confidence[p] <= MIN_CONFIDENCE) {
                    System.arraycopy(rgb, 3 * p, output, 3 * p, 3);
                    continue;
                }
                double blend = confidenceBlend(confidence[p]);
                double position = Math.min(MAX_SIGMA, SIGMA_PER_PLANE * distance)
                        * KERNEL_STEPS / MAX_SIGMA;
                int lower = (int) position;
                int upper = Math.min(KERNEL_STEPS, lower + 1);
                double fraction = position - lower;
                float[] a = KERNELS[lower], b = KERNELS[upper];
                int radius = Math.min(MAX_RADIUS,
                        (int) Math.ceil(2.5 * upper * MAX_SIGMA / KERNEL_STEPS));
                double red = 0, green = 0, blue = 0, total = 0;
                for (int v = Math.max(-radius, -y); v <= Math.min(radius, height - 1 - y); v++) {
                    int row = (y + v) * width;
                    int kernelRow = (v + MAX_RADIUS) * KERNEL_SIDE + MAX_RADIUS;
                    for (int u = Math.max(-radius, -x); u <= Math.min(radius, width - 1 - x); u++) {
                        int q = row + x + u;
                        if (!known(depth[q], confidence[q], planeCount)) continue;
                        double difference = depth[q] - depth[p];
                        // Compact support: adjacent discrete planes never exchange colour.
                        // Fractional estimates on one surface receive a smooth taper.
                        if (Math.abs(difference) >= 1) continue;
                        double surface = 1 - difference * difference;
                        int k = kernelRow + u;
                        // A neighbour crossing the uncertainty threshold must not suddenly
                        // inject its entire colour into another pixel's blur support.
                        double weight = (a[k] + fraction * (b[k] - a[k])) * surface * surface
                                * confidenceBlend(confidence[q]);
                        int source = 3 * q;
                        red += weight * LINEAR[rgb[source] & 0xffff];
                        green += weight * LINEAR[rgb[source + 1] & 0xffff];
                        blue += weight * LINEAR[rgb[source + 2] & 0xffff];
                        total += weight;
                    }
                }
                // The known centre has positive confidence and supplies non-empty support.
                // Fade the effect in linear light instead of switching from an unchanged
                // sharp sample to a full PSF at one noisy confidence threshold.
                int target = 3 * p;
                output[target] = encode((1 - blend) * LINEAR[rgb[target] & 0xffff] + blend * red / total);
                output[target + 1] = encode((1 - blend) * LINEAR[rgb[target + 1] & 0xffff] + blend * green / total);
                output[target + 2] = encode((1 - blend) * LINEAR[rgb[target + 2] & 0xffff] + blend * blue / total);
            }
        }
        var model = new ComponentColorModel(ColorSpace.getInstance(ColorSpace.CS_sRGB),
                false, false, Transparency.OPAQUE, DataBuffer.TYPE_USHORT);
        var raster = Raster.createInterleavedRaster(new DataBufferUShort(output, output.length),
                width, height, 3 * width, 3, new int[] {0, 1, 2}, null);
        return new BufferedImage(model, raster, false, null);
    }

    /** Output storage plus shared lookup tables; caller-owned RGB/depth arrays are excluded. */
    static long workingBytes(int width, int height) {
        return 6L * pixelCount(width, height)
                + (65536L + (KERNEL_STEPS + 1L) * KERNEL_SIDE * KERNEL_SIDE) * Float.BYTES;
    }

    private static int pixelCount(int width, int height) {
        if (width <= 0 || height <= 0) throw new IllegalArgumentException("Canvas dimensions must be positive");
        return Math.multiplyExact(width, height);
    }

    private static boolean known(float depth, float confidence, int count) {
        return Float.isFinite(depth) && depth >= 1 && depth <= count
                && Float.isFinite(confidence) && confidence >= MIN_CONFIDENCE && confidence <= 1;
    }

    private static double confidenceBlend(float confidence) {
        if (confidence <= MIN_CONFIDENCE) return 0;
        if (confidence >= FULL_CONFIDENCE) return 1;
        double t = (confidence - MIN_CONFIDENCE) / (double) (FULL_CONFIDENCE - MIN_CONFIDENCE);
        return t * t * (3 - 2 * t);
    }

    private static float[] linearTable() {
        var values = new float[65536];
        for (int i = 0; i < values.length; i++) {
            double encoded = i / 65535.0;
            values[i] = (float) (encoded <= 0.04045 ? encoded / 12.92
                    : Math.pow((encoded + 0.055) / 1.055, 2.4));
        }
        return values;
    }

    private static short encode(double linear) {
        double value = Math.clamp(linear, 0, 1);
        double encoded = value <= 0.0031308 ? 12.92 * value
                : 1.055 * Math.pow(value, 1 / 2.4) - 0.055;
        return (short) Math.clamp(Math.round(65535 * encoded), 0, 65535);
    }

    private static float[][] kernels() {
        var result = new float[KERNEL_STEPS + 1][KERNEL_SIDE * KERNEL_SIDE];
        result[0][MAX_RADIUS * KERNEL_SIDE + MAX_RADIUS] = 1;
        for (int i = 1; i <= KERNEL_STEPS; i++) {
            double sigma = i * MAX_SIGMA / KERNEL_STEPS;
            int radius = Math.min(MAX_RADIUS, (int) Math.ceil(2.5 * sigma));
            for (int y = -radius; y <= radius; y++) {
                for (int x = -radius; x <= radius; x++) {
                    result[i][(y + MAX_RADIUS) * KERNEL_SIDE + x + MAX_RADIUS]
                            = (float) Math.exp(-(x * x + y * y) / (2 * sigma * sigma));
                }
            }
        }
        return result;
    }
}
