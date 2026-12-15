package com.photographer.focusstack.analysis.service;

import java.awt.Transparency;
import java.awt.color.ColorSpace;
import java.awt.image.BufferedImage;
import java.awt.image.ComponentColorModel;
import java.awt.image.DataBuffer;

/** Streaming RGB16 average in developed sRGB, registered to the first exposure. */
final class BurstAverage {
    private final BufferedImage reference;
    private final int width, height;
    private final int[] sums;
    private final byte[] counts;

    BurstAverage(BufferedImage reference) {
        this.reference = reference;
        width = reference.getWidth();
        height = reference.getHeight();
        check(reference);
        sums = new int[Math.multiplyExact(3, width * height)];
        counts = new byte[width * height];
        accumulate(reference, 0, 0);
    }

    private void check(BufferedImage frame) {
        var model = frame.getColorModel();
        if (width < 32 || height < 32 || frame.getWidth() != width || frame.getHeight() != height
                || !model.getColorSpace().isCS_sRGB() || model.hasAlpha()
                || model.getComponentSize(0) != 16 || model.getTransferType() != DataBuffer.TYPE_USHORT) {
            throw new IllegalArgumentException("Use matching CR3 or 16-bit sRGB frames without alpha, at least 32 × 32");
        }
    }

    void add(BufferedImage image) {
        check(image);
        int dx = 0, dy = 0;
        long best = error(image, 0, 0);
        for (int j = -4; j <= 4; j++) {
            for (int i = -4; i <= 4; i++) {
                long score = error(image, i, j);
                if (score < best) {
                    dx = i;
                    dy = j;
                    best = score;
                }
            }
        }
        accumulate(image, dx, dy);
    }

    private long error(BufferedImage image, int dx, int dy) {
        long sum = 0;
        int step = Math.max(1, Math.max(width, height) / 160);
        for (int y = 4; y < height - 4; y += step) {
            for (int x = 4; x < width - 4; x += step) {
                int difference = image.getRaster().getSample(x + dx, y + dy, 1)
                        - reference.getRaster().getSample(x, y, 1);
                sum += Math.min(Math.abs(difference), 4096);
            }
        }
        return sum;
    }

    private void accumulate(BufferedImage image, int dx, int dy) {
        int[] rgb = new int[3];
        for (int y = Math.max(0, -dy); y < Math.min(height, height - dy); y++) {
            pixels: for (int x = Math.max(0, -dx); x < Math.min(width, width - dx); x++) {
                image.getRaster().getPixel(x + dx, y + dy, rgb);
                for (int c = 0; c < 3; c++) {
                    if (Math.abs(rgb[c] - reference.getRaster().getSample(x, y, c)) > 3072) continue pixels;
                }
                int k = y * width + x;
                for (int c = 0; c < 3; c++) sums[3 * k + c] += rgb[c];
                counts[k]++;
            }
        }
    }

    BufferedImage finish() {
        var model = new ComponentColorModel(ColorSpace.getInstance(ColorSpace.CS_sRGB),
                false, false, Transparency.OPAQUE, DataBuffer.TYPE_USHORT);
        var raster = model.createCompatibleWritableRaster(width, height);
        for (int k = 0; k < counts.length; k++) {
            int n = counts[k];
            for (int c = 0; c < 3; c++) raster.setSample(k % width, k / width, c, (sums[3 * k + c] + n / 2) / n);
        }
        return new BufferedImage(model, raster, false, null);
    }
}
