package com.photographer.focusstack.analysis.service;

import java.awt.image.BufferedImage;
import java.util.concurrent.Executor;

/** Focus measure, optional registration and colour combination for equally sized frames. */
public enum FocusFusion {
    PIXEL, REGIONAL, ADAPTIVE, ADAPTIVE_AUTO, ADAPTIVE_FIXED, ADAPTIVE_GUARDED;

    public boolean adaptive() {
        return this == ADAPTIVE || this == ADAPTIVE_AUTO || this == ADAPTIVE_FIXED || this == ADAPTIVE_GUARDED;
    }

    interface Accumulator {
        /** Consumes the frame synchronously. The caller may reuse its storage after this returns. */
        void add(BufferedImage frame);
        BufferedImage image();

        /** Final result. The caller transfers ownership of an optional, fully consumed RAW raster. */
        default BufferedImage finish(BufferedImage destination) {
            return image();
        }

        default int locallyAdjustedFrames() {
            return 0;
        }

        default int adjustedFrames() {
            return 0;
        }
    }

    Accumulator accumulator(BufferedImage first) {
        return accumulator(first, Runnable::run, 1);
    }

    Accumulator accumulator(BufferedImage first, Executor executor, int bands) {
        return switch (this) {
            case PIXEL -> new ImageJStackMerger.ColorAccumulator(first);
            case REGIONAL -> new RegionalFocusFusion(first);
            case ADAPTIVE, ADAPTIVE_AUTO, ADAPTIVE_FIXED, ADAPTIVE_GUARDED ->
                    new AdaptiveFocusFusion(first, executor, bands, FocusGradients.INSTANCE, this);
        };
    }

    long workingBytes(int width, int height, int workers) {
        long pixels = (long) width * height;
        return switch (this) {
            case PIXEL -> 8 * pixels; // output and winning response
            case REGIONAL -> 4 * Float.BYTES * pixels + RegionalFocusFusion.rowBytes(width);
            case ADAPTIVE, ADAPTIVE_AUTO, ADAPTIVE_FIXED, ADAPTIVE_GUARDED -> AdaptiveFocusFusion.workingBytes(width, height, workers)
                    + (this == ADAPTIVE_GUARDED ? 6 * pixels : 0);
        };
    }
}
