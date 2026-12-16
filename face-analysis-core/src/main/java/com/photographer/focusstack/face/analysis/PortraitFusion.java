package com.photographer.focusstack.face.analysis;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.util.Map;
import static com.photographer.focusstack.face.analysis.PortraitFace.grey;

/**
 * Single-subject fusion. The reference owns all geometry, expression and background.
 * Contributions are bounded differences from it, never a chain of frame-to-frame warps.
 */
public final class PortraitFusion {
    /** Messages are suitable for display. Decoder and file system errors stay private. */
    public static final class InvalidPortrait extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;
        public InvalidPortrait(String message) { super(message); }
    }

    public record Settings(int texture, int light, int blend, boolean doubleSize, boolean focusStack,
                           Map<PortraitFocusStack.Area, PortraitFace.Point> targets) {
        public Settings(int texture, int light, int blend, boolean doubleSize) {
            this(texture, light, blend, doubleSize, false, Map.of());
        }

        public Settings {
            targets = Map.copyOf(targets);
            if (focusStack && (doubleSize || blend == 0)) throw new InvalidPortrait("Stack at native size with positive blend");
            if (!focusStack && !targets.isEmpty()) throw new InvalidPortrait("Markers require a focus stack");
            if (texture < 0 || texture > 100 || light < -50 || light > 50 || blend < 0 || blend > 100) {
                throw new InvalidPortrait("Texture and blend range from 0 to 100, light from -50 to 50");
            }
            if (doubleSize && blend == 0) throw new InvalidPortrait("2× needs multi-frame blending");
        }
    }

    public enum Use { REFERENCE, CONTRIBUTED, NO_FACE, POSE, MOTION, DISABLED, NOT_SHARPER }
    public record Result(BufferedImage image, long blendedPixels, long rejectedEdges, long rejectedChanges, long clippedPixels) {}
    private final PortraitFace face;
    private final PortraitFace.Mask mask;
    private final Settings settings;
    private final int width, height, scale, outWidth, outHeight;
    private final int[] reference;
    private final java.awt.image.Raster deep;
    private final float[] red, green, blue, weights;
    private int phases;
    private long rejectedSamples;

    public PortraitFusion(BufferedImage anchor, PortraitFace face, Settings settings) {
        if (settings.focusStack()) throw new InvalidPortrait("Use PortraitFocusStack for a focus series");
        width = anchor.getWidth();
        height = anchor.getHeight();
        if (!face.usable(width, height)) throw new InvalidPortrait("Choose a larger, nearly frontal face");
        this.face = face;
        this.mask = new PortraitFace.Mask(face);
        this.settings = settings;
        scale = settings.doubleSize ? 2 : 1;
        outWidth = Math.multiplyExact(width, scale);
        outHeight = Math.multiplyExact(height, scale);
        deep = PortraitSamples.deep(anchor) ? anchor.getRaster() : null;
        reference = anchor.getRGB(0, 0, width, height, null, 0, width);
        int n = Math.multiplyExact(outWidth, outHeight);
        red = new float[n];
        green = new float[n];
        blue = new float[n];
        weights = new float[n];
    }

    public Use add(BufferedImage image, PortraitFace landmarks) {
        if (image.getWidth() != width || image.getHeight() != height) {
            throw new InvalidPortrait("All portraits must have the same size");
        }
        if (settings.blend == 0) return Use.DISABLED;
        if (landmarks == null || !landmarks.usable(width, height)) return Use.NO_FACE;
        var donor = PortraitSamples.deep(image) ? image.getRaster() : null;
        int[] source = image.getRGB(0, 0, width, height, null, 0, width);
        var motion = new PortraitMotion(face, landmarks, width, height, reference, source);
        if (!motion.consistent(face, landmarks)) return Use.POSE;
        var grid = motion.new Grid(face);
        int phase = phase(grid);
        if (phase < 0) return Use.MOTION;
        boolean used = false;
        int margin = (int) Math.ceil(2.2 * face.span() * scale);
        int cx = (int) (face.nose().x() * scale), cy = (int) (face.nose().y() * scale);
        for (int j = Math.max(0, cy - margin); j < Math.min(outHeight, cy + margin); j++) {
            double y = coordinate(j, height);
            for (int i = Math.max(0, cx - margin); i < Math.min(outWidth, cx + margin); i++) {
                double x = coordinate(i, width);
                if (mask.weight(x, y) <= 0) continue;
                var m = grid.at(x, y);
                if (m.confidence() < .25) continue;
                double sx = x + m.dx(), sy = y + m.dy();
                if (sx < 0 || sy < 0 || sx >= width - 1 || sy >= height - 1) continue;
                int ref = sample(reference, x, y), rgb = sample(source, sx, sy);
                double delta = Math.max(Math.abs(grey(ref) - grey(rgb)),
                        .55 * Math.max(Math.abs((ref & 255) - (rgb & 255)), Math.max(
                        Math.abs((ref >> 16 & 255) - (rgb >> 16 & 255)), Math.abs((ref >> 8 & 255) - (rgb >> 8 & 255)))));
                if (delta >= 26) continue;
                if (novelEdge(x, y, sx, sy, source)) {
                    rejectedSamples++;
                    continue;
                }
                double w = (settings.blend / 70.) * m.confidence() * Math.min(1, (26 - delta) / 14)
                        * m.detail() * m.detail();
                if (scale == 2) w *= precision(sx, sy);
                int k = j * outWidth + i;
                if (deep != null && donor != null) {
                    red[k] += (float) (w * (PortraitSamples.sample(donor, sx, sy, 0) - PortraitSamples.sample(deep, x, y, 0)));
                    green[k] += (float) (w * (PortraitSamples.sample(donor, sx, sy, 1) - PortraitSamples.sample(deep, x, y, 1)));
                    blue[k] += (float) (w * (PortraitSamples.sample(donor, sx, sy, 2) - PortraitSamples.sample(deep, x, y, 2)));
                } else {
                    red[k] += (float) (w * ((rgb >> 16 & 255) - (ref >> 16 & 255)));
                    green[k] += (float) (w * ((rgb >> 8 & 255) - (ref >> 8 & 255)));
                    blue[k] += (float) (w * ((rgb & 255) - (ref & 255)));
                }
                weights[k] += (float) w;
                used = true;
            }
        }
        if (used) phases |= 1 << phase;
        return used ? Use.CONTRIBUTED : Use.MOTION;
    }

    private boolean novelEdge(double x, double y, double sx, double sy, int[] source) {
        if (x < 1 || y < 1 || x >= width - 2 || y >= height - 2
                || sx < 1 || sy < 1 || sx >= width - 2 || sy >= height - 2) return false;
        return contradictory(slope(reference, x, y, 1, 0), slope(source, sx, sy, 1, 0))
                || contradictory(slope(reference, x, y, 0, 1), slope(source, sx, sy, 0, 1));
    }

    private int slope(int[] pixels, double x, double y, int dx, int dy) {
        return grey(sample(pixels, x + dx, y + dy)) - grey(sample(pixels, x - dx, y - dy));
    }

    private static boolean contradictory(int base, int donor) {
        return Math.abs(donor) > 30 && (Math.abs(base) < 5 || donor * base < 0);
    }

    // Reject an inconsistent face before changing any accumulated sample. Quantize
    // supported local offsets into integer, half-x, half-y and half-xy phases.
    private int phase(PortraitMotion.Grid grid) {
        int tested = 0, good = 0;
        int[] votes = new int[4];
        int step = Math.max(1, (int) (face.span() / 20));
        for (int y = 0; y < height; y += step) {
            for (int x = 0; x < width; x += step) {
                if (mask.weight(x, y) < .5) continue;
                tested++;
                var m = grid.at(x, y);
                if (m.confidence() < .35) continue;
                good++;
                int bucket = (fraction(m.dx()) > .25 ? 1 : 0) + (fraction(m.dy()) > .25 ? 2 : 0);
                votes[bucket]++;
            }
        }
        if (good < 12 || good < .42 * tested) return -1;
        int best = 0;
        for (int i = 1; i < votes.length; i++) if (votes[i] > votes[best]) best = i;
        return votes[best] >= .35 * good ? best : 0;
    }

    private static double fraction(double x) { return Math.abs(x - Math.rint(x)); }

    // 2x reconstruction puts greater weight on observations near actual sensor samples.
    private static double precision(double x, double y) {
        return 1 / (.25 + 6 * (fraction(x) * fraction(x) + fraction(y) * fraction(y)));
    }

    private double coordinate(int i, int length) {
        return Math.min((double) i / scale, length - 1);
    }

    public Result finish() {
        if (scale == 2 && Integer.bitCount(phases & 14) < 2) {
            throw new InvalidPortrait("Too little subpixel diversity for 2×. Try native size.");
        }
        var result = deep != null ? PortraitSamples.create(outWidth, outHeight) : new BufferedImage(outWidth, outHeight, BufferedImage.TYPE_INT_RGB);
        int[] out = deep != null ? null : ((DataBufferInt) result.getRaster().getDataBuffer()).getData();
        long blended = 0, rejected = 0, clipped = 0;
        int radius = Math.clamp((int) Math.round(face.span() / 70), 1, 8);
        for (int j = 0; j < outHeight; j++) {
            double y = coordinate(j, height);
            for (int i = 0; i < outWidth; i++) {
                double x = coordinate(i, width);
                int k = j * outWidth + i;
                int ref = sample(reference, x, y);
                double alpha = mask.weight(x, y);
                if (alpha == 0) {
                    if (deep != null) PortraitSamples.render(result, deep, i, j, x, y, 0, 0, 0);
                    else out[k] = ref;
                    continue;
                }
                double divisor = weights[k] + (scale == 1 ? 1 : precision(x, y));
                double r = red[k] / divisor, g = green[k] / divisor, b = blue[k] / divisor;
                double limit = Math.max(Math.abs(r), Math.max(Math.abs(g), Math.abs(b)));
                // Apply a final per-pixel limit after weighting all observations.
                if (limit > 12) {
                    rejected++;
                    r = g = b = 0;
                } else if (weights[k] > 0) {
                    blended++;
                }
                int luma = grey(ref);
                double fine = luma - surround(x, y, radius);
                double local = luma - surround(x, y, 4 * radius);
                double adjustment = settings.texture * .01 * Math.clamp(fine * .55 + local * .20, -14, 14)
                        + settings.light * .5 * (1 - Math.pow((luma - 127.5) / 127.5, 2));
                int rr = (int) Math.round((ref >> 16 & 255) + alpha * (r + adjustment));
                int gg = (int) Math.round((ref >> 8 & 255) + alpha * (g + adjustment));
                int bb = (int) Math.round((ref & 255) + alpha * (b + adjustment));
                if (rr < 0 || rr > 255 || gg < 0 || gg > 255 || bb < 0 || bb > 255) clipped++;
                if (deep != null) PortraitSamples.render(result, deep, i, j, x, y,
                        alpha * (r + adjustment), alpha * (g + adjustment), alpha * (b + adjustment));
                else out[k] = Math.clamp(rr, 0, 255) << 16 | Math.clamp(gg, 0, 255) << 8 | Math.clamp(bb, 0, 255);
            }
        }
        return new Result(result, blended, rejectedSamples, rejected, clipped);
    }

    private double surround(double x, double y, int d) {
        return .25 * (grey(sample(reference, Math.max(0, x - d), y))
                + grey(sample(reference, Math.min(width - 1, x + d), y))
                + grey(sample(reference, x, Math.max(0, y - d)))
                + grey(sample(reference, x, Math.min(height - 1, y + d))));
    }

    private int sample(int[] pixels, double x, double y) {
        int i = (int) x, j = (int) y;
        int k = j * width + i;
        if (x == i && y == j) return pixels[k];
        int next = i < width - 1 ? 1 : 0, row = j < height - 1 ? width : 0;
        int top = mix(pixels[k], pixels[k + next], x - i);
        int bottom = mix(pixels[k + row], pixels[k + row + next], x - i);
        return mix(top, bottom, y - j);
    }

    private static int mix(int a, int b, double t) {
        int result = 0;
        for (int shift = 0; shift < 24; shift += 8) {
            int v = a >> shift & 255;
            result |= (int) Math.round(v + t * ((b >> shift & 255) - v)) << shift;
        }
        return result;
    }
}
