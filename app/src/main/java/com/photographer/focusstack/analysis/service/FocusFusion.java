package com.photographer.focusstack.analysis.service;

import java.awt.image.BufferedImage;

/** Local focus measure and colour combination for equally sized, aligned frames. */
public enum FocusFusion {
    PIXEL, REGIONAL;

    interface Accumulator {
        void add(BufferedImage frame);
        BufferedImage image();
    }

    Accumulator accumulator(BufferedImage first) {
        return switch (this) {
            case PIXEL -> new ImageJStackMerger.ColorAccumulator(first);
            case REGIONAL -> new RegionalFocusFusion(first);
        };
    }

    long workingBytes(int width, int height) {
        long pixels = (long) width * height;
        return switch (this) {
            case PIXEL -> 8 * pixels; // output and winning response
            case REGIONAL -> 4 * Float.BYTES * pixels + RegionalFocusFusion.rowBytes(width);
        };
    }
}
