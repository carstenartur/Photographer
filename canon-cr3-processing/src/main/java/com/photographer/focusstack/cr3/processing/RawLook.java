package com.photographer.focusstack.cr3.processing;

import com.photographer.focusstack.cr3.raw.Cr3Workers;
import java.awt.image.BufferedImage;

/** Explicit display choices. DEFAULT preserves the original Java rendering. */
public enum RawLook {
    DEFAULT, CAMERA, NATURAL, LINEAR;

    public boolean fitted(String model, int style) {
        return this == CAMERA && ToneModel.supports(model, style) &&
                ("Canon EOS R5".equalsIgnoreCase(model) || "Canon EOS R7".equalsIgnoreCase(model)
                        || "Canon EOS-1D X Mark III".equalsIgnoreCase(model));
    }

    /** Joint fit with the CAMERA curve on gallery samples 4696, 5634 and 4654. */
    public static double[][] displayMatrix() {
        return new double[][]{{1.77, -.97, .20}, {-.24, 1.53, -.29}, {-.04, -.53, 1.57}};
    }

    /** A pointwise transform for completed planar sRGB16 rows. */
    @FunctionalInterface
    public interface Rows {
        /** Transform the half-open pixel range without retaining the arrays. */
        void apply(short[][] bands, int start, int end);
    }

    /** Resolve the display transform once before decoding a strip or frame. */
    public Rows rows(String model, int style) {
        if (this == LINEAR) return null;
        if (this != NATURAL && !fitted(model, style)) {
            return CameraToneCurve.supports(model, style)
                    ? (bands, first, end) -> CameraToneCurve.transform16(bands[0], bands[1], bands[2], first, end)
                    : null;
        }
        int[] lut = this == NATURAL ? Tables.NATURAL : Tables.CAMERA;
        return (bands, first, end) -> {
            for (short[] band : bands) {
                for (int i = first; i < end; i++) band[i] = (short) lut[band[i] & 0xffff];
            }
        };
    }

    public void apply(BufferedImage image, String model, int style, int workers) {
        if (this == LINEAR) return;
        if (this != NATURAL && !fitted(model, style)) {
            CameraToneCurve.apply(image, model, style, workers);
            return;
        }
        var raster = image.getRaster();
        int max = raster.getSampleModel().getSampleSize(0) == 16 ? 65535 : 255;
        int[] lut = this == NATURAL ? Tables.NATURAL : Tables.CAMERA;
        short[][] bands = Pixels.denseRgb16Bands(image);
        if (bands != null) {
            int stripes = Cr3Workers.count(workers, Pixels.maxStripes(image.getWidth(), image.getHeight()));
            Cr3Workers.run(stripes, stripe -> {
                int first = image.getWidth() * Pixels.stripeStart(stripe, image.getHeight(), stripes);
                int end = image.getWidth() * Pixels.stripeStart(stripe + 1, image.getHeight(), stripes);
                for (short[] band : bands) {
                    for (int i = first; i < end; i++) band[i] = (short) lut[band[i] & 0xffff];
                }
            });
            return;
        }
        int[] row = new int[image.getWidth() * 3];
        for (int y = 0; y < image.getHeight(); y++) {
            raster.getPixels(0, y, image.getWidth(), 1, row);
            for (int i = 0; i < row.length; i++) {
                row[i] = max == 255 ? (lut[row[i] * 257] + 128) / 257 : lut[row[i]];
            }
            raster.setPixels(0, y, image.getWidth(), 1, row);
        }
    }

    private static final class Tables {
        static final int[] NATURAL = new int[65536], CAMERA = new int[65536];
        static {
            for (int i = 0; i < NATURAL.length; i++) {
                double code = i / 65535.0;
                double x = code <= .04045 ? code / 12.92 : Math.pow((code + .055) / 1.055, 2.4);
                NATURAL[i] = encode(2 * x / (1 + x));
                CAMERA[i] = encode(.1 * x + .9 / (1 + Math.exp(-2.215) * Math.pow((1 - x) / x, 1.508)));
            }
        }

        static int encode(double value) {
            return (int) Math.round(65535 * SrgbConverter.linearToSrgb(value));
        }
    }
}
