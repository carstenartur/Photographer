package com.photographer.focusstack.analysis.service;

import java.util.ArrayList;
import java.util.List;

/**
 * Registers a stationary scene to the first readable exposure. Coordinates map output pixels
 * into the original raster, so a long sweep never chains resampling or accumulates drift.
 */
final class FocusRegistration {
    record Mapping(double scale, double dx, double dy) {
        static final Mapping IDENTITY = new Mapping(1, 0, 0);

        // RMS motion of pixel centres for a centred scale and translation. Ignore small
        // estimates in the conservative mode, where resampling can erase fine detail.
        boolean significant(int width, int height) {
            double variance = ((double) width * width + (double) height * height - 2) / 12;
            double zoom = scale - 1;
            return dx * dx + dy * dy + zoom * zoom * variance >= 1.5 * 1.5;
        }

        double sourceX(double x, int width) {
            return scale * x + (1 - scale) * (width - 1) * 0.5 + dx;
        }

        double sourceY(double y, int height) {
            return scale * y + (1 - scale) * (height - 1) * 0.5 + dy;
        }
    }

    private static final class Level {
        private final int width, height;
        private final byte[] grey;
        // Only the moving full-resolution level borrows the caller's packed RGB.
        // The reference and all coarser levels retain their own luminance.
        private int[] borrowed;

        Level(int width, int height, boolean movingBase) {
            this.width = width;
            this.height = height;
            grey = movingBase ? null : new byte[Math.multiplyExact(width, height)];
        }

        private static int luminance(int v) {
            return (54 * (v >> 16 & 255) + 183 * (v >> 8 & 255) + 19 * (v & 255) + 128) >> 8;
        }

        int at(int i) {
            return grey == null ? luminance(borrowed[i]) : grey[i] & 255;
        }

        void reduce(Level from) {
            for (int y = 0; y < height; y++) {
                int i = 2 * y * from.width;
                for (int x = 0; x < width; x++, i += 2) {
                    int j = i + from.width;
                    grey[y * width + x] = (byte) ((from.at(i) + from.at(i + 1)
                            + from.at(j) + from.at(j + 1) + 2) >> 2);
                }
            }
        }

        double sample(double x, double y) {
            int i = (int) y * width + (int) x;
            double u = x - (int) x, v = y - (int) y;
            return (1 - v) * ((1 - u) * at(i) + u * at(i + 1))
                    + v * ((1 - u) * at(i + width) + u * at(i + width + 1));
        }
    }

    private final List<Level> reference = new ArrayList<>();
    private final List<Level> current = new ArrayList<>();
    private final LocalFocusRegistration local;
    private boolean locallyAdjusted;
    private boolean started;
    private boolean lowTexture;

    private final boolean conservative;

    FocusRegistration(int width, int height) {
        this(width, height, false);
    }

    FocusRegistration(int width, int height, boolean conservative) {
        this.conservative = conservative;
        local = !conservative && Math.min(width, height) >= 128 ? new LocalFocusRegistration(width, height) : null;
        while (Math.min(width, height) >= 32) {
            reference.add(new Level(width, height, false));
            current.add(new Level(width, height, current.isEmpty()));
            if (Math.max(width, height) < 112) {
                break;
            }
            width /= 2;
            height /= 2;
        }
    }

    Mapping estimate(int[] rgb) {
        locallyAdjusted = false;
        if (reference.isEmpty() || (lowTexture && local == null)) {
            return Mapping.IDENTITY;
        }
        var pyramid = started ? current : reference;
        var base = pyramid.getFirst();
        if (started) {
            base.borrowed = rgb;
        } else {
            for (int i = 0; i < base.grey.length; i++) base.grey[i] = (byte) Level.luminance(rgb[i]);
        }
        try {
            for (int i = 1; i < (lowTexture ? 2 : pyramid.size()); i++) {
                pyramid.get(i).reduce(pyramid.get(i - 1));
            }
            Mapping map = globalMapping();
            if (conservative && !map.significant(base.width, base.height)) return Mapping.IDENTITY;
            if (local != null && map.equals(Mapping.IDENTITY)) {
                locallyAdjusted = local.estimate(pyramid.get(1).grey);
            }
            return map;
        } finally {
            base.borrowed = null;
        }
    }

    boolean locallyAdjusted() {
        return locallyAdjusted;
    }

    void correctRow(int[] input, int[] row, int y) {
        if (locallyAdjusted) local.correct(input, row, y);
    }

    static int sample(int[] input, int width, int p, int fx, int fy) {
        int a = interpolate(input[p], input[p + 1], fx);
        int b = interpolate(input[p + width], input[p + width + 1], fx);
        return interpolate(a, b, fy);
    }

    private static int interpolate(int a, int b, int fraction) {
        int rb = (a & 0xff00ff) * (256 - fraction) + (b & 0xff00ff) * fraction + 0x800080;
        int g = (a & 0xff00) * (256 - fraction) + (b & 0xff00) * fraction + 0x8000;
        return (rb >>> 8 & 0xff00ff) | (g >>> 8 & 0xff00);
    }

    private Mapping globalMapping() {
        if (lowTexture) return Mapping.IDENTITY;
        if (!started) {
            started = true;
            var ref = reference.getFirst();
            lowTexture = correlation(ref, ref, Mapping.IDENTITY, 91) < 0;
            return Mapping.IDENTITY;
        }

        // Periodic fine lines can disappear completely when binned. Start at the
        // coarsest level with observable variation, retaining the native fallback.
        int last = reference.size() - 1;
        while (last > 0 && (flat(reference.get(last)) || flat(current.get(last)))) {
            last--;
        }
        var template = reference.get(last);
        var target = current.get(last);
        Mapping guess = search(template, target, Math.min(7, template.width / 16),
                Math.min(7, template.height / 16), 1, 5, 0.04);
        // Keep a second hypothesis close to the optical axis. Repeating patterns can
        // produce a stronger integral-pixel match several periods away.
        Mapping centre = search(template, target, 2, 2, 0.25, 6, 0.01);
        for (int i = last; i >= 0; i--) {
            if (i < last) {
                guess = new Mapping(guess.scale, 2 * guess.dx, 2 * guess.dy);
                centre = new Mapping(centre.scale, 2 * centre.dx, 2 * centre.dy);
            }
            Mapping previous = guess;
            guess = refine(reference.get(i), current.get(i), guess);
            centre = previous.equals(centre) ? guess : refine(reference.get(i), current.get(i), centre);
        }
        // Confirm on a denser grid. Repeated patterns, featureless or unrelated images
        // and negligible improvements should not cause the original to be resampled.
        var ref = reference.getFirst();
        var moving = current.getFirst();
        double before = correlation(ref, moving, Mapping.IDENTITY, 91);
        double after = correlation(ref, moving, guess, 91);
        double alternative = correlation(ref, moving, centre, 91);
        if (alternative > after) {
            guess = centre;
            after = alternative;
        }
        // Correlation ignores amplitude. An interpolated one-pixel grating can tie
        // a perfect translation while losing most of its contrast.
        var integral = new Mapping(1, Math.rint(guess.dx), Math.rint(guess.dy));
        double translated = correlation(ref, moving, integral, 91);
        if (translated >= after - 1e-8) {
            guess = integral;
            after = translated;
        }
        // Defocus can reduce native correlation despite excellent low-frequency agreement.
        int divisor = 1 << last;
        var small = new Mapping(guess.scale, guess.dx / divisor, guess.dy / divisor);
        boolean consistent = after >= 0.90 || after >= 0.65 && correlation(template, target, small, 64) >= 0.90;
        if (!consistent || Math.abs(guess.scale - 1) >= 0.199
                || after - before < Math.max(0.0002, (1 - before) * 0.05)) {
            return Mapping.IDENTITY;
        }
        // Smooth changes in illumination alone can yield very high intensity
        // correlation at a completely spurious scale. Require matching edges too.
        for (int level = 0; level <= last; level++) {
            double factor = 1 << level;
            var fit = new Mapping(guess.scale, guess.dx / factor, guess.dy / factor);
            Level a = reference.get(level), b = current.get(level);
            double edges = edgeCorrelation(a, b, fit);
            if (edges > 0.45 && edges > edgeCorrelation(a, b, Mapping.IDENTITY) + 0.001) {
                return contradictsBroadEdges(ref, moving, guess) ? Mapping.IDENTITY : guess;
            }
        }
        return Mapping.IDENTITY;
    }

    // Blur can invert fine gratings. Veto a phase match only when averaging out
    // fine detail shows both a close stationary match and a substantial regression.
    private static boolean contradictsBroadEdges(Level ref, Level moving, Mapping map) {
        int w = ref.width, h = ref.height;
        double stationary = 0, shifted = 0;
        int count = 0;
        for (int y = 0; y <= h - 4; y += Math.max(3, h / 40)) {
            double v = map.sourceY(y, h);
            if (v < 0 || v + 3 * map.scale >= h - 1) continue;
            for (int x = 0; x <= w - 4; x += Math.max(3, w / 40)) {
                double u = map.sourceX(x, w);
                if (u < 0 || u + 3 * map.scale >= w - 1) continue;
                int a = 0, b = 0;
                double c = 0;
                for (int j = 0; j < 4; j++) {
                    for (int i = 0; i < 4; i++) {
                        int k = (y + j) * w + x + i;
                        a += ref.at(k);
                        b += moving.at(k);
                        c += moving.sample(u + i * map.scale, v + j * map.scale);
                    }
                }
                stationary += (a - b) * (a - b);
                shifted += (a - c) * (a - c);
                count++;
            }
        }
        double unit = 256.0 * count;
        return stationary < 64 * unit && shifted > 2 * stationary + unit;
    }

    private static double edgeCorrelation(Level ref, Level moving, Mapping map) {
        int w = ref.width, h = ref.height;
        double dot = 0, aa = 0, bb = 0;
        int n = 0;
        for (int y = h / 5; y < h - h / 5 - 1; y += Math.max(1, h / 96)) {
            double v = map.sourceY(y, h);
            for (int x = w / 5; x < w - w / 5 - 1; x += Math.max(1, w / 96)) {
                double u = map.sourceX(x, w);
                int p = y * w + x;
                int a = ref.grey[p] & 255;
                int ax = a - (ref.grey[p + 1] & 255), ay = a - (ref.grey[p + w] & 255);
                double b = moving.sample(u, v);
                double bx = b - moving.sample(u + map.scale, v), by = b - moving.sample(u, v + map.scale);
                dot += ax * bx + ay * by;
                aa += ax * ax + ay * ay;
                bb += bx * bx + by * by;
                n++;
            }
        }
        return Math.min(aa, bb) < 4 * n ? -1 : dot / Math.sqrt(aa * bb);
    }

    private static boolean flat(Level level) {
        return correlation(level, level, Mapping.IDENTITY, 32) < 0;
    }

    private static Mapping search(Level ref, Level moving, int rx, int ry, double step,
                                  int scales, double scaleStep) {
        Mapping best = Mapping.IDENTITY;
        double high = correlation(ref, moving, best, 32);
        for (int y = -ry; y <= ry; y++) {
            for (int x = -rx; x <= rx; x++) {
                for (int z = -scales; z <= scales; z++) {
                    var candidate = new Mapping(1 + z * scaleStep, x * step, y * step);
                    double score = correlation(ref, moving, candidate, 32);
                    // Prefer smaller shifts in a periodic texture.
                    if (score > high + 1e-8 || Math.abs(score - high) < 1e-8
                            && step * step * (x * x + y * y) < best.dx * best.dx + best.dy * best.dy) {
                        best = candidate;
                        high = score;
                    }
                }
            }
        }
        return best;
    }

    private static Mapping refine(Level ref, Level moving, Mapping best) {
        double high = correlation(ref, moving, best, 53);
        for (double step = 0.5; step >= 0.03125; step *= 0.5) {
            double zoom = 2 * step / Math.max(ref.width, ref.height);
            for (int axis = 0; axis < 3; axis++) {
                var origin = best;
                for (int sign = -1; sign <= 1; sign += 2) {
                    var candidate = new Mapping(origin.scale + (axis == 2 ? sign * zoom : 0),
                            origin.dx + (axis == 0 ? sign * step : 0), origin.dy + (axis == 1 ? sign * step : 0));
                    double score = correlation(ref, moving, candidate, 53);
                    if (score > high) {
                        high = score;
                        best = candidate;
                    }
                }
            }
        }
        return best;
    }

    // Zero-mean normalised correlation on a fixed interior (same support for every candidate).
    private static double correlation(Level ref, Level moving, Mapping m, int samples) {
        int w = ref.width, h = ref.height;
        if (Math.abs(m.scale - 1) > 0.20 || Math.abs(m.dx) > 0.075 * w || Math.abs(m.dy) > 0.075 * h) {
            return -1;
        }
        int left = (w + 5) / 6, top = (h + 5) / 6;
        int sx = Math.max(1, w / samples), sy = Math.max(1, h / samples);
        double a = 0, b = 0, aa = 0, bb = 0, ab = 0;
        int n = 0;
        // A regular grid can completely miss one-pixel lines or sample only the
        // interiors of wider stripes. Jitter inside each stratum deterministically.
        for (int j = 0; j < (h - 2 * top) / sy; j++) {
            int y = top + position(j, sy);
            double v = m.sourceY(y, h);
            for (int k = 0; k < (w - 2 * left) / sx; k++) {
                int x = left + position(k, sx);
                double r = ref.at(y * w + x);
                double s = moving.sample(m.sourceX(x, w), v);
                a += r;
                b += s;
                aa += r * r;
                bb += s * s;
                ab += r * s;
                n++;
            }
        }
        double va = aa - a * a / n, vb = bb - b * b / n;
        return Math.min(va, vb) < 4 * n ? -1 : (ab - a * b / n) / Math.sqrt(va * vb);
    }

    private static int position(int i, int stride) {
        // Fractional parts of multiples of the golden ratio, in unsigned fixed point.
        return i * stride + (int) (Integer.toUnsignedLong(i * 0x9e3779b9) * stride >>> 32);
    }
}
