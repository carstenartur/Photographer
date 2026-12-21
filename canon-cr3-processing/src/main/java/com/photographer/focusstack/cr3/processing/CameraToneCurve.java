package com.photographer.focusstack.cr3.processing;

import com.photographer.focusstack.cr3.raw.Cr3Workers;

import java.awt.image.BufferedImage;
import java.util.Arrays;

/**
 * Camera-like display contrast measured from paired Canon JPEG and developed RGB16 images.
 * A single monotone curve is shared by the verified camera/style combinations. It adjusts
 * the largest linear channel and applies the same gain to all three, preserving linear RGB
 * ratios, neutral greys, black and white. The fit is documented in scripts/research/camera-tone.
 */
public final class CameraToneCurve {
    private static final int MAX = 65535;
    // mapPeak(x) >= 0.1*x, so the exact low segment ends no later
    // than sRGB(0.0031308 / 0.1) = 0.1941... . Allow a full fifth.
    private static final int LOW_CODES = MAX / 5 + 1;
    private static final double SRGB_OFFSET = .055 * MAX;

    private CameraToneCurve() {}

    /**
     * Returns the array payload first allocated by supported display tone. These
     * tables are shared across imports and workers. Querying this estimate does
     * not initialize them; array headers and collector reserves are not included.
     */
    public static long estimateTableBytes() {
        return (MAX + 1L) * (2 * Double.BYTES + Character.BYTES) + (long) LOW_CODES * Double.BYTES;
    }

    /** Returns whether this camera and recorded Canon Picture Style have been evaluated. */
    public static boolean supports(String cameraModel, int pictureStyle) {
        return ToneModel.supports(cameraModel, pictureStyle);
    }

    /**
     * Applies the curve to an 8- or 16-bit three-channel sRGB image in place.
     * Returns false and leaves the image intact when the capture is outside the evaluated set.
     * Source regions and subsampled reads use the same curve as a complete frame.
     */
    public static boolean apply(BufferedImage image, String cameraModel, int pictureStyle, int maxWorkers) {
        if (!supports(cameraModel, pictureStyle)) return false;
        int bits = image.getSampleModel().getSampleSize(0);
        if (!image.getColorModel().getColorSpace().isCS_sRGB() || (bits != 8 && bits != 16)
                || !Arrays.equals(image.getSampleModel().getSampleSize(), new int[]{bits, bits, bits})) {
            throw new IllegalArgumentException("Camera tone requires three 8- or 16-bit sRGB channels");
        }
        var bands = Pixels.denseRgb16Bands(image);
        if (bands != null) {
            int width = image.getWidth(), height = image.getHeight();
            int stripes = Cr3Workers.count(maxWorkers, Pixels.maxStripes(width, height));
            Cr3Workers.run(stripes, stripe -> {
                int first = width * Pixels.stripeStart(stripe, height, stripes);
                int end = width * Pixels.stripeStart(stripe + 1, height, stripes);
                transform16(bands[0], bands[1], bands[2], first, end);
            });
        } else if (bits == 8) {
            Pixels.transform(image, maxWorkers, CameraToneCurve::transform8);
        } else {
            // Other legal layouts, including interleaved destinations and translated subimages.
            Cr3Workers.count(maxWorkers, 1);
            var raster = image.getRaster();
            int[] row = new int[3 * image.getWidth()];
            for (int y = 0; y < image.getHeight(); y++) {
                raster.getPixels(0, y, image.getWidth(), 1, row);
                for (int i = 0; i < row.length; i += 3) {
                    int peak = Math.max(row[i], Math.max(row[i + 1], row[i + 2]));
                    row[i] = applyGain(row[i], peak);
                    row[i + 1] = applyGain(row[i + 1], peak);
                    row[i + 2] = applyGain(row[i + 2], peak);
                }
                raster.setPixels(0, y, image.getWidth(), 1, row);
            }
        }
        return true;
    }

    private static final class Display {
        static final short[] LUT = new short[MAX + 1];
        static {
            for (int i = 0; i <= MAX; i++) {
                double x = (double) i / MAX;
                LUT[i] = Pixels.linear16(MAX * (.1 * x + .9 / (1 + Math.exp(-2.215) * Math.pow((1 - x) / x, 1.508))));
            }
        }
    }

    private static final class Linear {
        static final double[] SCALE = new double[MAX + 1];

        static {
            SCALE[0] = SCALE[MAX] = 1;
            for (int i = 1; i < MAX; i++) {
                double x = (double) i / MAX;
                SCALE[i] = mapPeak(x) / x;
            }
        }
    }

    /**
     * Apply the default camera contrast before the display transfer function.
     * The image must be an owned dense linear RGB16 development.
     * @param image image to update in place
     * @param fitted whether the capture uses the fitted display matrix
     * @param maxWorkers maximum parallelism or zero for the available processors
     */
    public static void applyLinear16(BufferedImage image, boolean fitted, int maxWorkers) {
        finishCamera16(image, true, fitted, false, maxWorkers);
    }

    private static final class Transfer {
        static final short[] SRGB = new short[MAX + 1];
        static {
            for (int i = 0; i <= MAX; i++) {
                SRGB[i] = (short) Math.round(MAX * SrgbConverter.linearToSrgb((double) i / MAX));
            }
        }
    }

    /**
     * Finish an owned sRGB destination containing linear camera samples.
     * @param image dense sRGB16 destination with pending linear values
     * @param toned whether to apply the camera look
     * @param fitted whether the capture uses the fitted display matrix
     * @param maxWorkers maximum parallelism or zero for automatic selection
     */
    public static void finishSrgb16(BufferedImage image, boolean toned, boolean fitted, int maxWorkers) {
        finishCamera16(image, toned, fitted, true, maxWorkers);
    }

    private static void finishCamera16(BufferedImage image, boolean toned, boolean fitted, boolean srgb, int maxWorkers) {
        int width = image.getWidth(), height = image.getHeight();
        var bands = BayerDemosaicer.rgb16DestinationBanks(image, width, height, srgb);
        if (bands == null) throw new IllegalArgumentException("Expected dense RGB16 with matching transfer");
        short[] transfer = srgb ? Transfer.SRGB : null;
        int workers = Cr3Workers.count(maxWorkers, Pixels.maxStripes(width, height));
        Cr3Workers.run(workers, worker -> {
            int first = width * Pixels.stripeStart(worker, height, workers);
            int end = width * Pixels.stripeStart(worker + 1, height, workers);
            if (!toned || fitted) {
                short[] lut = toned ? Display.LUT : transfer;
                for (short[] band : bands) {
                    if (toned && srgb) {
                        for (int i = first; i < end; i++) band[i] = transfer[lut[band[i] & MAX] & MAX];
                    } else {
                        for (int i = first; i < end; i++) band[i] = lut[band[i] & MAX];
                    }
                }
                return;
            }
            short[] red = bands[0], green = bands[1], blue = bands[2];
            for (int i = first; i < end; i++) {
                int r = red[i] & MAX, g = green[i] & MAX, b = blue[i] & MAX;
                double scale = Linear.SCALE[Math.max(r, Math.max(g, b))];
                int r16 = (int) (r * scale + 0.5);
                int g16 = (int) (g * scale + 0.5);
                int b16 = (int) (b * scale + 0.5);
                red[i] = srgb ? transfer[r16] : (short) r16;
                green[i] = srgb ? transfer[g16] : (short) g16;
                blue[i] = srgb ? transfer[b16] : (short) b16;
            }
        });
    }

    static void transform16(short[] red, short[] green, short[] blue, int first, int end) {
        for (int i = first; i < end; i++) {
            int r = Short.toUnsignedInt(red[i]), g = Short.toUnsignedInt(green[i]), b = Short.toUnsignedInt(blue[i]);
            int peak = Math.max(r, Math.max(g, b));
            if (peak == MAX) continue;
            if (Math.min(r, Math.min(g, b)) > Tables.POWER_CUTOFF[peak]) {
                double scale = Tables.POWER_SCALE[peak];
                red[i] = (short) power(r, scale);
                green[i] = (short) power(g, scale);
                blue[i] = (short) power(b, scale);
            } else {
                red[i] = (short) applyGain(r, peak);
                green[i] = (short) applyGain(g, peak);
                blue[i] = (short) applyGain(b, peak);
            }
        }
    }

    private static int transform8(int argb) {
        int r = ((argb >>> 16) & 255) * 257, g = ((argb >>> 8) & 255) * 257, b = (argb & 255) * 257;
        int peak = Math.max(r, Math.max(g, b));
        if (peak == MAX) return argb;
        return (argb & 0xff000000) | (encode8(r, peak) << 16) | (encode8(g, peak) << 8) | encode8(b, peak);
    }

    private static int encode8(int channel, int peak) {
        return Math.min(254, (applyGain(channel, peak) + 128) / 257);
    }

    private static int power(int channel, double scale) {
        return Math.min(MAX - 1, (int) ((channel + SRGB_OFFSET) * scale - SRGB_OFFSET + .5));
    }

    private static int applyGain(int channel, int peak) {
        // In the power segment, forward(gain * inverse(sRGB)) is affine in the original code.
        // The per-peak cutoff requires both the input and the scaled output to be in that segment.
        if (channel == 0 || peak == MAX) return channel;
        if (channel > Tables.POWER_CUTOFF[peak]) {
            return power(channel, Tables.POWER_SCALE[peak]);
        }
        return Short.toUnsignedInt(Srgb16Encoder.encode(Tables.LINEAR[channel] * Tables.GAIN[peak]));
    }

    static double mapPeak(double x) {
        return ToneModel.mapPeak(x);
    }

    /** Initialized only for supported display tone; coverage queries and explicit neutral imports allocate none. */
    private static final class Tables {
        static final double[] LINEAR = new double[LOW_CODES];
        static final double[] GAIN = new double[MAX + 1];
        static final double[] POWER_SCALE = new double[MAX + 1];
        static final char[] POWER_CUTOFF = new char[MAX + 1];
        static {
            for (int i = 0; i <= MAX; i++) {
                double code = (double) i / MAX;
                double linear = code <= .04045 ? code / 12.92 : Math.pow((code + .055) / 1.055, 2.4);
                double gain = i == 0 ? 1 : mapPeak(linear) / linear;
                if (i < LOW_CODES) LINEAR[i] = linear;
                GAIN[i] = gain;
                POWER_SCALE[i] = Math.pow(gain, 1 / 2.4);
                int cutoff = (int) Math.ceil(MAX * Math.max(.04045, SrgbConverter.linearToSrgb(.0031308 / gain)));
                if (cutoff >= LOW_CODES) throw new IllegalStateException("Tone curve exceeds low segment");
                POWER_CUTOFF[i] = (char) cutoff;
            }
        }
    }
}
