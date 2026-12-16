package com.photographer.focusstack.analysis.service;

import java.awt.image.BufferedImage;

/** Independent diagnostics; these proxies are not optical quality labels. */
final class DepthMetrics {
    private DepthMetrics() {}

    record Edges(double precision, double recall, double f1) {}

    static boolean validDepth(float depth) {
        return Float.isFinite(depth) && depth >= 0.1f && depth <= 4f;
    }

    /** Three-pixel bands around observed jumps greater than 10 cm and 10% of nearer depth. */
    static boolean[] boundaryBand(float[] depth, int width, int height, int radius) {
        if (depth.length != Math.multiplyExact(width, height) || radius < 0) {
            throw new IllegalArgumentException("Invalid depth shape or band radius");
        }
        var edge = new boolean[depth.length];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int p = y * width + x;
                if (x + 1 < width && jump(depth[p], depth[p + 1])) edge[p] = edge[p + 1] = true;
                if (y + 1 < height && jump(depth[p], depth[p + width])) edge[p] = edge[p + width] = true;
            }
        }
        var band = new boolean[depth.length];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                if (!edge[y * width + x]) continue;
                for (int j = Math.max(0, y - radius); j <= Math.min(height - 1, y + radius); j++) {
                    for (int i = Math.max(0, x - radius); i <= Math.min(width - 1, x + radius); i++) {
                        if (validDepth(depth[j * width + i])) band[j * width + i] = true;
                    }
                }
            }
        }
        return band;
    }

    private static boolean jump(float a, float b) {
        return validDepth(a) && validDepth(b) && Math.abs(a - b) > Math.max(0.1f, 0.1f * Math.min(a, b));
    }

    /** Label-boundary agreement is invariant to permuting integer focus indices. */
    static Edges edgeScores(float[] reference, float[] planes, int width, int height, int tolerance) {
        if (reference.length != planes.length || reference.length != Math.multiplyExact(width, height)) {
            throw new IllegalArgumentException("Mismatched depth maps");
        }
        var valid = new boolean[reference.length];
        for (int y = 4; y < height - 4; y++) {
            for (int x = 4; x < width - 4; x++) {
                int p = y * width + x;
                valid[p] = validDepth(reference[p]) && Float.isFinite(planes[p]) && planes[p] >= 1;
            }
        }
        var truth = new boolean[reference.length];
        var prediction = new boolean[reference.length];
        for (int y = 4; y < height - 4; y++) {
            for (int x = 4; x < width - 4; x++) {
                int p = y * width + x;
                if (!valid[p]) continue;
                if (x + 1 < width - 4 && valid[p + 1]) {
                    if (jump(reference[p], reference[p + 1])) truth[p] = truth[p + 1] = true;
                    if (Math.round(planes[p]) != Math.round(planes[p + 1])) prediction[p] = prediction[p + 1] = true;
                }
                if (y + 1 < height - 4 && valid[p + width]) {
                    if (jump(reference[p], reference[p + width])) truth[p] = truth[p + width] = true;
                    if (Math.round(planes[p]) != Math.round(planes[p + width])) prediction[p] = prediction[p + width] = true;
                }
            }
        }
        var nearTruth = expand(truth, valid, width, height, tolerance);
        var nearPrediction = expand(prediction, valid, width, height, tolerance);
        int predicted = 0, expected = 0, correct = 0, recovered = 0;
        for (int i = 0; i < reference.length; i++) {
            if (prediction[i]) {
                predicted++;
                if (nearTruth[i]) correct++;
            }
            if (truth[i]) {
                expected++;
                if (nearPrediction[i]) recovered++;
            }
        }
        if (expected == 0) return new Edges(Double.NaN, Double.NaN, Double.NaN);
        double precision = predicted == 0 ? 0 : (double) correct / predicted;
        double recall = (double) recovered / expected;
        return new Edges(precision, recall, precision + recall == 0 ? 0 : 2 * precision * recall / (precision + recall));
    }

    private static boolean[] expand(boolean[] edge, boolean[] valid, int width, int height, int radius) {
        if (radius < 0) throw new IllegalArgumentException("Negative tolerance");
        var result = new boolean[edge.length];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                if (!edge[y * width + x]) continue;
                for (int j = Math.max(0, y - radius); j <= Math.min(height - 1, y + radius); j++) {
                    for (int i = Math.max(0, x - radius); i <= Math.min(width - 1, x + radius); i++) {
                        if (valid[j * width + i]) result[j * width + i] = true;
                    }
                }
            }
        }
        return result;
    }

    static float[] luma(BufferedImage image) {
        int width = image.getWidth(), height = image.getHeight();
        int[] pixels = image.getRGB(0, 0, width, height, null, 0, width);
        var result = new float[pixels.length];
        for (int i = 0; i < pixels.length; i++) {
            int rgb = pixels[i];
            result[i] = .2126f * (rgb >> 16 & 255) + .7152f * (rgb >> 8 & 255) + .0722f * (rgb & 255);
        }
        return result;
    }

    static double envelopeExcess(float value, float minimum, float maximum) {
        return Math.max(0, Math.max(minimum - value, value - maximum));
    }

    static double maskedMae(float[] actual, float[] reference, boolean[] mask) {
        if (actual.length != reference.length || actual.length != mask.length) {
            throw new IllegalArgumentException("Mismatched metric arrays");
        }
        double sum = 0;
        int count = 0;
        for (int i = 0; i < mask.length; i++) {
            if (mask[i] && Float.isFinite(actual[i]) && Float.isFinite(reference[i])) {
                sum += Math.abs(actual[i] - reference[i]);
                count++;
            }
        }
        return count == 0 ? Double.NaN : sum / count;
    }

    /** RMS Sobel gradient on the box interior, with no samples crossing the box boundary. */
    static double tenengrad(float[] image, int width, int left, int top, int boxWidth, int boxHeight) {
        if (boxWidth < 3 || boxHeight < 3) return Double.NaN;
        double squares = 0;
        for (int y = top + 1; y < top + boxHeight - 1; y++) {
            for (int x = left + 1; x < left + boxWidth - 1; x++) {
                int p = y * width + x;
                double dx = image[p - width + 1] + 2 * image[p + 1] + image[p + width + 1]
                        - image[p - width - 1] - 2 * image[p - 1] - image[p + width - 1];
                double dy = image[p + width - 1] + 2 * image[p + width] + image[p + width + 1]
                        - image[p - width - 1] - 2 * image[p - width] - image[p - width + 1];
                squares += (dx * dx + dy * dy) / 16;
            }
        }
        return Math.sqrt(squares / ((boxWidth - 2.) * (boxHeight - 2.)));
    }
}
