package com.photographer.focusstack.face.analysis;

import com.photographer.focusstack.face.analysis.PortraitFace.Point;
import com.photographer.focusstack.face.analysis.PortraitFusion.InvalidPortrait;
import com.photographer.focusstack.face.analysis.PortraitFusion.Settings;
import com.photographer.focusstack.face.analysis.PortraitFusion.Use;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.photographer.focusstack.face.analysis.PortraitFace.grey;

/** Native-resolution focus stacking with a fixed reference for pose, colour and expression. */
public final class PortraitFocusStack {
    public enum Area { NOSE, LEFT_EYE, RIGHT_EYE, MOUTH, LEFT_EAR, RIGHT_EAR, HAIR, CHIN, NECK }
    public enum State { OUTSIDE, LOW_DETAIL, MOTION, NO_PEAK, SOFT, RETAINED, IMPROVED }
    public record Assessment(Area area, int x, int y, int radius, State state, int peakFrame,
                             int comparableFrames, double referenceDetail, double peakDetail, double fusedDetail) {}
    public record Output(PortraitFusion.Result result, List<Assessment> areas, Set<Integer> contributors) {}

    private final PortraitFace face;
    private final int width, height, step;
    private final int[] reference;
    private final java.awt.image.Raster deep;
    private final Settings settings;
    private final List<Tile> tiles = new ArrayList<>();
    private final Map<Area, Tile> targets = new EnumMap<>(Area.class);
    private final double cx, cy, u, v, extent;
    private long blocked;
    private final PortraitExposure.Blend exposure;
    private final Set<Integer> hdrContributors = new HashSet<>();

    public static PortraitFocusStack burst(BufferedImage anchor, PortraitFace face, int position, double ev) {
        return new PortraitFocusStack(anchor, face, new Settings(0, 0, 100, false, true, Map.of()),
                position, new PortraitExposure(anchor, ev));
    }

    public long shadowPixels() { return exposure.shadows; }
    public long liftedPixels() { return exposure.lifted; }

    /** Require a usable exposure at near-peak detail for both ends of each region's range. */
    public boolean coversExposure(Area area, double calibratedPeak) {
        var t = targets.get(area);
        return t != null && Math.min(t.darkDetail, t.brightDetail) >= Math.max(3, .85 * Math.max(calibratedPeak, t.peak));
    }

    public PortraitFocusStack(BufferedImage anchor, PortraitFace face, Settings settings, int position) {
        this(anchor, face, settings, position, null);
    }

    private PortraitFocusStack(BufferedImage anchor, PortraitFace face, Settings settings, int position,
                               PortraitExposure base) {
        this.face = face;
        this.settings = settings;
        width = anchor.getWidth();
        height = anchor.getHeight();
        if (!face.usable(width, height) || !settings.focusStack()) throw new InvalidPortrait("Invalid stack reference");
        deep = PortraitSamples.deep(anchor) ? anchor.getRaster() : null;
        exposure = base == null ? null : new PortraitExposure.Blend(anchor, base);
        reference = base == null ? anchor.getRGB(0, 0, width, height, null, 0, width) : base.proxy;
        double d = face.span();
        extent = .28 * d;
        step = Math.clamp((int) Math.round(.105 * d), 6, 40);
        cx = (face.left().x() + face.right().x()) * .5;
        cy = (face.left().y() + face.right().y()) * .5;
        u = (face.right().x() - face.left().x()) / (d * d);
        v = (face.right().y() - face.left().y()) / (d * d);
        for (Area area : Area.values()) {
            if (area == Area.NECK && base == null && !settings.targets().containsKey(area)) continue;
            Point defaultPoint = estimate(area, face);
            Point p = settings.targets().getOrDefault(area, defaultPoint);
            double tolerance = switch (area) {
                case LEFT_EYE, RIGHT_EYE, MOUTH -> .16;
                default -> .65;
            };
            if (settings.targets().containsKey(area) && (p.distance(defaultPoint) > tolerance * d
                    || !(p.x() >= 0 && p.x() < width && p.y() >= 0 && p.y() < height))) {
                throw new InvalidPortrait("Keep each marker near the corresponding part of the head");
            }
            targets.put(area, new Tile((int) Math.round(p.x()), (int) Math.round(p.y()),
                    radius(face), position));
            if (base != null) targets.get(area).examine(base);
        }
        // Overlapping tents partition the head into small independently selected patches.
        int margin = (int) Math.ceil(2.4 * d);
        for (int y = Math.max(step, (int) cy - margin); y < Math.min(height - step, cy + margin); y += step) {
            for (int x = Math.max(step, (int) cx - margin); x < Math.min(width - step, cx + margin); x += step) {
                if (mask(x, y) > 0) {
                    var tile = new Tile(x, y, step, position);
                    tiles.add(tile);
                    if (base != null) exposure.add(base, x, y, 0, 0, step, tile.initial, true);
                }
            }
        }
    }

    static int radius(PortraitFace face) {
        return Math.clamp((int) Math.round(.16 * face.span()), 6, 48);
    }

    static Point estimate(Area area, PortraitFace face) {
        return switch (area) {
            case NOSE -> face.nose();
            case LEFT_EYE -> face.left();
            case RIGHT_EYE -> face.right();
            case MOUTH -> new Point((face.mouthLeft().x() + face.mouthRight().x()) / 2,
                    (face.mouthLeft().y() + face.mouthRight().y()) / 2);
            case LEFT_EAR -> point(face, -1.22, .32);
            case RIGHT_EAR -> point(face, 1.22, .32);
            case HAIR -> point(face, 0, -1.05);
            case CHIN -> point(face, 0, 1.40);
            case NECK -> point(face, 0, 1.97);
        };
    }

    private static Point point(PortraitFace face, double x, double y) {
        double cx = (face.left().x() + face.right().x()) * .5;
        double cy = (face.left().y() + face.right().y()) * .5;
        double dx = face.right().x() - face.left().x(), dy = face.right().y() - face.left().y();
        return new Point(cx + x * dx - y * dy, cy + x * dy + y * dx);
    }

    private static double square(double x) { return x * x; }

    private double mask(int x, int y) {
        double a = (x - cx) * u + (y - cy) * v;
        double b = (y - cy) * u - (x - cx) * v;
        double head = (1 - square(a / 1.4) - square((b - .1) / 1.73)) * 6;
        if (targets.containsKey(Area.NECK)) {
            head = Math.max(head, (1 - square(a / .82) - square((b - 1.83) / .56)) * 4);
        }
        if (head >= 1) return 1;
        if (Math.abs(a) > 2.3 || Math.abs(b) > 2.4) return 0;
        for (Tile p : targets.values()) {
            if (!p.inside) continue;
            head = Math.max(head, 2 * (1 - (square((x - p.x) / extent) + square((y - p.y) / extent))));
        }
        return Math.clamp(head, 0, 1);
    }

    /** Source positions are one-based. A provisional contributor can be superseded by a sharper frame. */
    public Use add(BufferedImage frame, PortraitFace other, int position) {
        if (exposure != null) throw new InvalidPortrait("Each burst exposure needs its EV offset");
        return add(frame, other, position, null);
    }

    public Use addExposure(BufferedImage frame, PortraitFace other, int position, double ev) {
        if (exposure == null) throw new InvalidPortrait("Start with a bracketed portrait");
        return add(frame, other, position, new PortraitExposure(frame, ev));
    }

    private Use add(BufferedImage frame, PortraitFace other, int position, PortraitExposure donor) {
        if (frame.getWidth() != width || frame.getHeight() != height) throw new InvalidPortrait("Mismatched dimensions");
        if (other == null || !other.usable(width, height)) return Use.NO_FACE;
        int[] source = donor == null ? frame.getRGB(0, 0, width, height, null, 0, width) : donor.proxy;
        var motion = new PortraitMotion(face, other, width, height, reference, source);
        if (!motion.consistent(face, other)) return Use.POSE;
        var grid = motion.new Grid(face);
        // Reject changed expressions for the entire eye or mouth, including neighbouring tiles.
        var locked = new ArrayList<Tile>();
        for (Area a : List.of(Area.LEFT_EYE, Area.RIGHT_EYE, Area.MOUTH)) {
            Tile tile = targets.get(a);
            if (!tile.inside || !tile.align(source, grid, true)) locked.add(tile);
        }
        boolean usable = false;
        for (Tile target : targets.values()) {
            if (target.inside && !target.lockedBy(locked) && target.align(source, grid, false)) {
                target.observe(source, position, false, null);
                if (donor != null) target.examine(donor);
                usable = true;
            }
        }
        boolean selected = false;
        for (Tile tile : tiles) {
            if (tile.lockedBy(locked) || !tile.align(source, grid, false)) {
                blocked++;
                continue;
            }
            usable = true;
            if (donor == null) {
                selected |= tile.observe(source, position, true, PortraitSamples.deep(frame) ? frame.getRaster() : null);
            } else {
                double detail = detail(source, width, tile.x + tile.dx, tile.y + tile.dy, step);
                if (detail >= Math.max(1, .8 * tile.initial)) {
                    exposure.add(donor, tile.x, tile.y, tile.dx, tile.dy, step, detail, false);
                    selected = true;
                    hdrContributors.add(position);
                }
            }
        }
        return selected ? Use.CONTRIBUTED : usable ? Use.NOT_SHARPER : Use.MOTION;
    }

    private final class Tile {
        final int x, y, r;
        final boolean inside;
        final double initial;
        double min, peak, darkDetail, brightDetail;
        void examine(PortraitExposure source) {
            if (!inside) return;
            var reading = source.reading(x + dx, y + dy, r);
            if (reading.shadows()) darkDetail = Math.max(darkDetail, reading.detail());
            if (reading.highlights()) brightDetail = Math.max(brightDetail, reading.detail());
        }
        int winner, samples, dx, dy;
        short[] residual;
        boolean defocus;

        Tile(int x, int y, int r, int position) {
            this.x = x;
            this.y = y;
            this.r = r;
            inside = fits(x, y);
            initial = inside ? detail(reference, width, x, y, r) : 0;
            min = peak = initial;
            winner = inside ? position : 0;
            samples = inside ? 1 : 0;
        }

        boolean fits(int i, int j) {
            return i >= r && j >= r && i < width - r && j < height - r;
        }

        boolean lockedBy(List<Tile> locked) {
            for (Tile p : locked) {
                if (Math.abs(x - p.x) <= r + 2 * p.r && Math.abs(y - p.y) <= r + p.r) return true;
            }
            return false;
        }

        // Accept stationary tripod patches independently of landmark jitter. Use whole pixels
        // for the residual to avoid manufacturing sharpness differences by interpolation.
        boolean align(int[] src, PortraitMotion.Grid grid, boolean expression) {
            var match = grid.at(x, y);
            int mx = (int) Math.round(match.dx()), my = (int) Math.round(match.dy());
            dx = dy = 0;
            double loss = mismatch(src, 0, 0);
            if (match.confidence() >= .25 && fits(x + mx, y + my)) {
                double moving = mismatch(src, mx, my);
                if (moving + .015 < loss) {
                    dx = mx;
                    dy = my;
                    loss = moving;
                }
            }
            // Strong defocus changes eye contrast even without movement. Accept a
            // large change only if blurring the sharper patch explains it.
            defocus = false;
            if (loss > .05 && blurExplains(src)) {
                dx = dy = 0;
                defocus = true;
            }
            return defocus || loss < (expression ? .20 : .35);
        }

        boolean blurExplains(int[] source) {
            int spacing = Math.max(1, r / 4);
            // Compare both blur directions. Require a substantial reduction of the
            // original error at the same coordinates, including the surrounding lid.
            for (int d = 1; d <= 3; d++) {
                int border = Math.max(r, 2 * d + 2);
                if (x < border || y < border || x >= width - border || y >= height - border) continue;
                double before = 0, afterA = 0, afterB = 0;
                int n = 0, extent = Math.min(r, Math.min(Math.min(x, width - x - 1), Math.min(y, height - y - 1)) - 2 * d);
                for (int j = -extent; j <= extent; j += spacing) {
                    for (int i = -extent; i <= extent; i += spacing) {
                        int k = (y + j) * width + x + i;
                        int a = grey(reference[k]), b = grey(source[k]);
                        before += square(a - b);
                        afterA += square(average(reference, k, d) - b);
                        afterB += square(average(source, k, d) - a);
                        n++;
                    }
                }
                double error = Math.min(afterA, afterB);
                if (n >= 25 && error < 64 * n && error < .22 * before) return true;
            }
            return false;
        }

        double average(int[] pixels, int k, int d) {
            int sum = 0;
            for (int j = -2; j <= 2; j++) {
                for (int i = -2; i <= 2; i++) sum += grey(pixels[k + d * (j * width + i)]);
            }
            return sum / 25.;
        }

        // Low-frequency agreement allows a change of focus but penalizes shifts, occlusion and light changes.
        double mismatch(int[] src, int ox, int oy) {
            int stride = Math.max(1, r / 7);
            double sum = 0, squares = 0, error = 0;
            int n = 0;
            for (int j = y - r + stride; j <= y + r - stride; j += stride) {
                for (int i = x - r + stride; i <= x + r - stride; i += stride) {
                    int k = j * width + i;
                    double a = blur(reference, k, stride);
                    double b = blur(src, k + oy * width + ox, stride);
                    sum += a;
                    squares += a * a;
                    error += square(b - a);
                    n++;
                }
            }
            double variance = Math.max(0, squares / n - square(sum / n));
            return error / n / Math.min(625, 36 + variance);
        }

        boolean observe(int[] src, int position, boolean keep, java.awt.image.Raster donor) {
            double value = detail(src, width, x + dx, y + dy, r);
            samples++;
            min = Math.min(min, value);
            if (value <= peak) return false;
            peak = value;
            winner = position;
            if (!keep || peak < Math.max(3, initial * 1.035 + .15)) return false;
            if (residual == null) residual = new short[4 * r * r];
            double mean = 0;
            int offset = dy * width + dx;
            for (int j = y - r; j < y + r; j++) {
                for (int i = x - r; i < x + r; i++) {
                    int k = j * width + i;
                    mean += (deep != null && donor != null ? PortraitSamples.luma(donor, k + offset) - PortraitSamples.luma(deep, k) : grey(src[k + offset]) - grey(reference[k]));
                }
            }
            mean /= residual.length;
            int limit = defocus ? 115 : 35;
            for (int j = y - r, index = 0; j < y + r; j++) {
                for (int i = x - r; i < x + r; i++) {
                    int k = j * width + i;
                    double change = (deep != null && donor != null ? PortraitSamples.luma(donor, k + offset) - PortraitSamples.luma(deep, k) : grey(src[k + offset]) - grey(reference[k])) - mean;
                    residual[index++] = (short) Math.round(Math.clamp(change, -limit, limit) * (deep == null ? 1 : 257));
                }
            }
            return true;
        }

        Assessment assess(Area area, int[] pixels) {
            double actual = inside ? detail(pixels, width, x, y, r) : 0;
            State state;
            if (!inside) state = State.OUTSIDE;
            else if (samples < 2) state = State.MOTION;
            else if (peak < (exposure == null ? 5 : 3)) state = State.LOW_DETAIL;
            else if (peak - min < Math.max(.6, .1 * peak)) state = State.NO_PEAK;
            else if (actual < (exposure == null ? .9 * peak : Math.max(3, .85 * peak))) state = State.SOFT;
            else state = actual > 1.05 * initial ? State.IMPROVED : State.RETAINED;
            return new Assessment(area, x, y, r, state, winner, samples, initial, peak, actual);
        }
    }

    // A two-pixel gradient with an estimate of uncorrelated pixel noise removed.
    static double detail(int[] pixels, int width, int px, int py, int r) {
        double energy = 0, noise = 0;
        int n = 0;
        for (int j = py - r + 1; j < py + r; j++) {
            for (int i = px - r + 1; i < px + r; i++) {
                int k = j * width + i;
                int gx = grey(pixels[k + 1]) - grey(pixels[k - 1]);
                int gy = grey(pixels[k + width]) - grey(pixels[k - width]);
                int checker = grey(pixels[k]) + grey(pixels[k + width + 1])
                        - grey(pixels[k + 1]) - grey(pixels[k + width]);
                energy += Math.min(22500, gx * gx + gy * gy);
                noise += checker * checker;
                n++;
            }
        }
        return Math.sqrt(Math.max(0, (energy - 1.2 * noise) / n));
    }

    private double blur(int[] pixels, int k, int d) {
        return (4 * grey(pixels[k]) + grey(pixels[k - d]) + grey(pixels[k + d])
                + grey(pixels[k - width * d]) + grey(pixels[k + width * d])) / 8.;
    }

    private Output finishExposure() {
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                exposure.restoreBorder(x, y, mask(x, y));
            }
        }
        int[] output = exposure.image.getRGB(0, 0, width, height, null, 0, width);
        long changed = 0;
        for (int k = 0; k < output.length; k++) {
            if ((reference[k] & 0xffffff) != (output[k] & 0xffffff)) changed++;
        }
        var areas = targets.entrySet().stream().map(e -> e.getValue().assess(e.getKey(), output)).toList();
        return new Output(new PortraitFusion.Result(exposure.image, changed, 0, blocked, 0), areas,
                Set.copyOf(hdrContributors));
    }

    public Output finish() {
        if (exposure != null) return finishExposure();
        var contributors = new HashSet<Integer>();
        float[] delta = new float[reference.length];
        for (Tile tile : tiles) {
            if (tile.residual == null) continue;
            double strength = Math.min(1, (tile.peak - tile.initial) / (.15 * tile.peak));
            boolean used = false;
            for (int j = -step, index = 0; j < step; j++) {
                for (int i = -step; i < step; i++) {
                    double w = (1 - Math.abs(i) / (double) step) * (1 - Math.abs(j) / (double) step);
                    float value = (float) (w * strength * tile.residual[index++] / (deep == null ? 1 : 257));
                    delta[(tile.y + j) * width + tile.x + i] += value;
                    if (!used && Math.abs(value) * settings.blend() >= 50) {
                        used = Math.abs(value) * settings.blend() * mask(tile.x + i, tile.y + j) >= 50;
                    }
                }
            }
            if (used) contributors.add(tile.winner);
        }
        var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        int[] out = ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
        long blended = 0, clipped = 0;
        for (int k = 0; k < out.length; k++) {
            double change = delta[k] == 0 ? 0 : delta[k] * settings.blend() / 100. * mask(k % width, k / width);
            out[k] = adjust(reference[k], change);
            if ((reference[k] & 0xffffff) != out[k]) blended++;
        }
        // Measure the fused result before any finishing. A contrast slider cannot turn a gap green.
        var areas = targets.entrySet().stream().map(e -> e.getValue().assess(e.getKey(), out)).toList();
        var precise = deep == null ? null : PortraitSamples.create(width, height);
        int scale = Math.clamp((int) (face.span() / 60), 1, 8);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int k = y * width + x;
                double weight = mask(x, y);
                if (weight == 0) {
                    if (deep != null) PortraitSamples.render(precise, deep, x, y, x, y, 0, 0, 0);
                    continue;
                }
                int r = Math.min(Math.min(x, width - x - 1), Math.min(y, height - y - 1));
                int luma = grey(reference[k]);
                double fine = luma - blur(reference, k, Math.min(r, scale));
                double broad = luma - blur(reference, k, Math.min(r, 8 * scale));
                double finish = weight * (settings.texture() * .01 * Math.clamp(fine + .32 * broad, -14, 14)
                        + settings.light() * .5 * (1 - square((luma - 127.5) / 127.5)));
                if (deep != null) {
                    double correction = weight * delta[k] * settings.blend() / 100. + finish;
                    PortraitSamples.render(precise, deep, x, y, x, y, correction, correction, correction);
                }
                int adjusted = adjust(out[k], finish);
                if (clamps(reference[k], weight * delta[k] * settings.blend() / 100.) || clamps(out[k], finish)) clipped++;
                out[k] = adjusted;
            }
        }
        return new Output(new PortraitFusion.Result(deep == null ? image : precise, blended, 0, blocked, clipped), areas, blended == 0 ? Set.of() : Set.copyOf(contributors));
    }

    private static boolean clamps(int rgb, double delta) {
        for (int i = 0; i <= 16; i += 8) {
            long value = (rgb >> i & 255) + Math.round(delta);
            if (value < 0 || value > 255) return true;
        }
        return false;
    }

    private static int adjust(int rgb, double delta) {
        int d = (int) Math.round(delta);
        return (Math.clamp((rgb >> 16 & 255) + d, 0, 255) << 16)
                | (Math.clamp((rgb >> 8 & 255) + d, 0, 255) << 8) | Math.clamp((rgb & 255) + d, 0, 255);
    }
}
