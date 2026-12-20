package com.photographer.focusstack.analysis.service;

import java.awt.Transparency;
import java.awt.color.ColorSpace;
import java.awt.image.BufferedImage;
import java.awt.image.ComponentColorModel;
import java.awt.image.DataBuffer;
import java.awt.image.DataBufferInt;
import java.awt.image.DataBufferUShort;
import java.awt.image.Raster;
import java.util.Objects;

/**
 * Streaming relative focus-plane estimates on the first frame's canvas.
 * Photographic samples remain sRGB16; only the existing registration estimator uses
 * an RGB8 proxy. No physical distance or near-to-far ordering is inferred.
 */
final class FocusPlanes {
    private static final float MIN_RESPONSE = 1;
    private static final int SMOOTH_RADIUS = 3;
    private static final float[] RANGE_WEIGHTS = rangeWeights();
    private static final float[] SPATIAL_WEIGHTS = spatialWeights();
    private final int width, height, size;
    private final boolean multiscale, smooth;
    private final FocusRegistration registration;
    private final short[] sharp;
    private final byte[] winners;
    private final float[] peak, runner;
    private float[] depth, confidence;
    private int count, adjusted;

    FocusPlanes(int width, int height) {
        this(width, height, true, false, true);
    }

    /** Package-private ablations for the opt-in comparison. */
    FocusPlanes(int width, int height, boolean multiscale, boolean smooth, boolean register) {
        if (width <= 0 || height <= 0) throw new IllegalArgumentException("Canvas dimensions must be positive");
        this.width = width;
        this.height = height;
        size = Math.multiplyExact(width, height);
        this.multiscale = multiscale;
        this.smooth = smooth;
        registration = register ? new FocusRegistration(width, height, true) : null;
        sharp = new short[Math.multiplyExact(3, size)];
        winners = new byte[size];
        peak = new float[size];
        runner = new float[size];
    }

    /**
     * Conservative peak workspace including RGB16 output, alignment and smoothing.
     * The decoded source, decoder work and PNG encoder are reserved by SeriesProcessor.
     * Storage is independent of the number of frames; no complete stack is retained.
     */
    static long workingBytes(int width, int height) {
        if (width <= 0 || height <= 0) throw new IllegalArgumentException("Canvas dimensions must be positive");
        long pixels = Math.multiplyExact((long) width, height);
        return Math.addExact(Math.multiplyExact(64L, pixels), 2L << 20);
    }

    void add(BufferedImage image) {
        Objects.requireNonNull(image, "image");
        if (image.getWidth() != width || image.getHeight() != height) {
            throw new IllegalArgumentException("Frame size changed");
        }
        if (count == 48) throw new IllegalArgumentException("Use at most 48 focus frames");
        short[] samples = readSamples(image);
        FocusRegistration.Mapping mapping = FocusRegistration.Mapping.IDENTITY;
        if (registration != null) mapping = registration.estimate(proxy(samples));
        boolean[] valid = null;
        if (!mapping.equals(FocusRegistration.Mapping.IDENTITY)) {
            valid = new boolean[size];
            samples = align(samples, mapping, valid);
            adjusted++;
        }
        count++;
        depth = confidence = null;
        float[] luma = luminance(samples);
        double[] integral = responseIntegral(luma, valid);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int p = y * width + x;
                if (valid != null && !valid[p]) continue;
                float score = average(integral, x, y, 1);
                if (multiscale) score = 0.6f * score + 0.3f * average(integral, x, y, 3)
                        + 0.1f * average(integral, x, y, 7);
                if (count == 1 || score > peak[p]) {
                    runner[p] = peak[p];
                    peak[p] = score;
                    winners[p] = (byte) count;
                    System.arraycopy(samples, 3 * p, sharp, 3 * p, 3);
                } else {
                    runner[p] = Math.max(runner[p], score);
                }
            }
        }
    }

    private short[] readSamples(BufferedImage image) {
        var model = image.getColorModel();
        int maxBits = 0;
        for (int bits : model.getComponentSize()) maxBits = Math.max(maxBits, bits);
        var result = new short[3 * size];
        if (maxBits > 8) {
            if (!model.getColorSpace().isCS_sRGB() || model.hasAlpha()
                    || model.getNumColorComponents() != 3 || model.getTransferType() != DataBuffer.TYPE_USHORT
                    || model.getComponentSize(0) != 16 || model.getComponentSize(1) != 16
                    || model.getComponentSize(2) != 16) {
                throw new IllegalArgumentException("High precision frames must be 16-bit sRGB without alpha");
            }
            // Raster access respects band offsets, strides and child-raster translations.
            int[] row = new int[3 * width];
            for (int y = 0; y < height; y++) {
                image.getRaster().getPixels(0, y, width, 1, row);
                for (int i = 0; i < row.length; i++) result[3 * y * width + i] = (short) row[i];
            }
        } else {
            if (model.hasAlpha()) throw new IllegalArgumentException("Use photographs without alpha");
            int[] row = new int[width];
            for (int y = 0; y < height; y++) {
                image.getRGB(0, y, width, 1, row, 0, width);
                for (int x = 0; x < width; x++) {
                    int p = 3 * (y * width + x), rgb = row[x];
                    result[p] = (short) (257 * (rgb >>> 16 & 255));
                    result[p + 1] = (short) (257 * (rgb >>> 8 & 255));
                    result[p + 2] = (short) (257 * (rgb & 255));
                }
            }
        }
        return result;
    }

    private int[] proxy(short[] samples) {
        int[] rgb = new int[size];
        for (int p = 0; p < size; p++) {
            rgb[p] = ((samples[3 * p] & 65535) + 128) / 257 << 16
                    | ((samples[3 * p + 1] & 65535) + 128) / 257 << 8
                    | ((samples[3 * p + 2] & 65535) + 128) / 257;
        }
        return rgb;
    }

    private short[] align(short[] source, FocusRegistration.Mapping map, boolean[] valid) {
        var result = new short[source.length];
        for (int y = 0; y < height; y++) {
            double sy = map.sourceY(y, height);
            if (sy < 0 || sy > height - 1) continue;
            int y0 = (int) sy, y1 = Math.min(height - 1, y0 + 1);
            double fy = sy - y0;
            for (int x = 0; x < width; x++) {
                double sx = map.sourceX(x, width);
                if (sx < 0 || sx > width - 1) continue;
                int x0 = (int) sx, x1 = Math.min(width - 1, x0 + 1);
                double fx = sx - x0;
                int p = y * width + x;
                valid[p] = true;
                for (int c = 0; c < 3; c++) {
                    double top = (1 - fx) * (source[3 * (y0 * width + x0) + c] & 65535)
                            + fx * (source[3 * (y0 * width + x1) + c] & 65535);
                    double bottom = (1 - fx) * (source[3 * (y1 * width + x0) + c] & 65535)
                            + fx * (source[3 * (y1 * width + x1) + c] & 65535);
                    result[3 * p + c] = (short) Math.round((1 - fy) * top + fy * bottom);
                }
            }
        }
        return result;
    }

    private float[] luminance(short[] rgb) {
        var values = new float[size];
        for (int p = 0; p < size; p++) {
            values[p] = (54 * (rgb[3 * p] & 65535) + 183 * (rgb[3 * p + 1] & 65535)
                    + 19 * (rgb[3 * p + 2] & 65535)) / (256f * 257);
        }
        return values;
    }

    private double[] responseIntegral(float[] luma, boolean[] valid) {
        int stride = width + 1;
        var integral = new double[Math.multiplyExact(stride, height + 1)];
        for (int y = 0; y < height; y++) {
            double row = 0;
            for (int x = 0; x < width; x++) {
                float response = laplacian(luma, valid, x, y, 1);
                if (multiscale) response = 0.65f * response
                        + 0.25f * laplacian(luma, valid, x, y, 2) / 4
                        + 0.1f * laplacian(luma, valid, x, y, 4) / 16;
                row += response;
                integral[(y + 1) * stride + x + 1] = integral[y * stride + x + 1] + row;
            }
        }
        return integral;
    }

    private float laplacian(float[] luma, boolean[] valid, int x, int y, int step) {
        // Replicated optical borders are permitted; a registration hole never supplies evidence.
        int p = y * width + x;
        int left = y * width + Math.max(0, x - step), right = y * width + Math.min(width - 1, x + step);
        int up = Math.max(0, y - step) * width + x, down = Math.min(height - 1, y + step) * width + x;
        if (valid != null && (!valid[p] || !valid[left] || !valid[right] || !valid[up] || !valid[down])) return 0;
        return Math.abs(2 * luma[p] - luma[left] - luma[right])
                + Math.abs(2 * luma[p] - luma[up] - luma[down]);
    }

    private float average(double[] integral, int x, int y, int radius) {
        int x0 = Math.max(0, x - radius), y0 = Math.max(0, y - radius);
        int x1 = Math.min(width, x + radius + 1), y1 = Math.min(height, y + radius + 1), stride = width + 1;
        return (float) ((integral[y1 * stride + x1] - integral[y0 * stride + x1]
                - integral[y1 * stride + x0] + integral[y0 * stride + x0]) / ((x1 - x0) * (y1 - y0)));
    }

    MetricDepth.Map metricDepth(MetricDepth.Calibration calibration, String profile, double planeError) {
        if (count != calibration.metres().size()) throw new IllegalArgumentException("Plane count mismatch");
        return MetricDepth.convert(calibration, profile, width, height, depthValues(), confidenceValues(), planeError);
    }

    /** Relative plane winners on all pixels, including ones whose confidence is zero. */
    float[] depthValues() {
        finishEstimates();
        return depth.clone();
    }

    float[] confidenceValues() {
        finishEstimates();
        return confidence.clone();
    }

    int adjustedFrames() { return adjusted; }

    private void finishEstimates() {
        if (count < 2) throw new IllegalStateException("Use at least two focus frames");
        if (depth != null) return;
        depth = new float[size];
        confidence = new float[size];
        for (int p = 0; p < size; p++) {
            depth[p] = winners[p];
            confidence[p] = peak[p] < MIN_RESPONSE ? 0 : Math.clamp((peak[p] - runner[p]) / peak[p], 0, 1);
        }
        if (smooth) {
            depth = smooth(depth);
            depth = smooth(depth);
        }
    }

    /** Joint colour/confidence bilateral smoothing; it never creates confidence in a flat region. */
    private float[] smooth(float[] input) {
        var output = new float[size];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int p = y * width + x;
                float centre = input[p];
                double total = 0, sum = 0;
                for (int v = Math.max(-SMOOTH_RADIUS, -y); v <= Math.min(SMOOTH_RADIUS, height - 1 - y); v++) {
                    for (int u = Math.max(-SMOOTH_RADIUS, -x); u <= Math.min(SMOOTH_RADIUS, width - 1 - x); u++) {
                        int q = (y + v) * width + x + u;
                        if (q != p && confidence[q] == 0) continue;
                        if (confidence[p] >= DepthRefocus.MIN_CONFIDENCE && Math.abs(centre - input[q]) >= 1.5f) continue;
                        int difference = (Math.abs((sharp[3 * p] & 65535) - (sharp[3 * q] & 65535))
                                + 2 * Math.abs((sharp[3 * p + 1] & 65535) - (sharp[3 * q + 1] & 65535))
                                + Math.abs((sharp[3 * p + 2] & 65535) - (sharp[3 * q + 2] & 65535))) / 4;
                        float weight = SPATIAL_WEIGHTS[(v + SMOOTH_RADIUS) * (2 * SMOOTH_RADIUS + 1) + u + SMOOTH_RADIUS]
                                * RANGE_WEIGHTS[difference >>> 6] * (q == p ? Math.max(0.001f, confidence[q]) : confidence[q]);
                        sum += (double) weight * input[q];
                        total += weight;
                    }
                }
                output[p] = Math.clamp((float) (sum / total), 1, count);
            }
        }
        return output;
    }

    BufferedImage sharpImage() {
        if (count == 0) throw new IllegalStateException("No focus frames");
        var model = new ComponentColorModel(ColorSpace.getInstance(ColorSpace.CS_sRGB),
                false, false, Transparency.OPAQUE, DataBuffer.TYPE_USHORT);
        short[] copy = sharp.clone();
        var raster = Raster.createInterleavedRaster(new DataBufferUShort(copy, copy.length),
                width, height, 3 * width, 3, new int[] {0, 1, 2}, null);
        return new BufferedImage(model, raster, false, null);
    }

    BufferedImage render(SeriesProcessor.Mode mode, int plane) {
        Objects.requireNonNull(mode, "mode");
        if (plane < 1 || plane > count) throw new IllegalArgumentException("Choose a plane in the series");
        if (mode == SeriesProcessor.Mode.BURST) throw new IllegalArgumentException("Burst requires fixed focus");
        finishEstimates();
        if (mode == SeriesProcessor.Mode.REFOCUS) return DepthRefocus.render(width, height, sharp, depth, confidence, plane, count);
        var result = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        int[] pixels = ((DataBufferInt) result.getRaster().getDataBuffer()).getData();
        for (int p = 0; p < size; p++) {
            int value = mode == SeriesProcessor.Mode.CONFIDENCE ? Math.round(255 * confidence[p])
                    : confidence[p] < DepthRefocus.MIN_CONFIDENCE ? 0 : Math.round(1 + 254 * (depth[p] - 1) / (count - 1));
            pixels[p] = Math.clamp(value, 0, 255) * 0x10101;
        }
        return result;
    }

    private static float[] rangeWeights() {
        var result = new float[1024];
        for (int i = 0; i < result.length; i++) result[i] = (float) Math.exp(-Math.pow(i * 64.0 / 4096, 2) / 2);
        return result;
    }

    private static float[] spatialWeights() {
        int side = 2 * SMOOTH_RADIUS + 1;
        var result = new float[side * side];
        for (int y = -SMOOTH_RADIUS; y <= SMOOTH_RADIUS; y++) {
            for (int x = -SMOOTH_RADIUS; x <= SMOOTH_RADIUS; x++) {
                result[(y + SMOOTH_RADIUS) * side + x + SMOOTH_RADIUS] = (float) Math.exp(-(x * x + y * y) / 8.0);
            }
        }
        return result;
    }
}
