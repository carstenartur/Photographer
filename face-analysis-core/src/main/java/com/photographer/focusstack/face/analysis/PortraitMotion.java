package com.photographer.focusstack.face.analysis;

import static com.photographer.focusstack.face.analysis.PortraitFace.grey;
import com.photographer.focusstack.face.analysis.PortraitFace.Point;

/** Eye-line similarity followed by a grid of bounded, subpixel local translations. */
final class PortraitMotion {
    private final double a, b, tx, ty;
    private final int width, height, step, columns;
    private final int[] reference, source;

    PortraitMotion(PortraitFace base, PortraitFace other, int width, int height, int[] reference, int[] source) {
        this.width = width;
        this.height = height;
        this.reference = reference;
        this.source = source;
        double x = base.right().x() - base.left().x(), y = base.right().y() - base.left().y();
        double sx = other.right().x() - other.left().x(), sy = other.right().y() - other.left().y();
        a = (x * sx + y * sy) / (x * x + y * y);
        b = (x * sy - y * sx) / (x * x + y * y);
        tx = other.left().x() - a * base.left().x() + b * base.left().y();
        ty = other.left().y() - b * base.left().x() - a * base.left().y();
        step = Math.clamp((int) Math.round(base.span() * .15), 10, 64);
        columns = Math.ceilDiv(width, step) + 1;
    }

    boolean consistent(PortraitFace base, PortraitFace other) {
        double span = other.span();
        return Math.abs(a - 1) <= .09 && Math.abs(b) <= .10
                && base.nose().distance(other.nose()) < .40 * span
                && error(base.nose(), other.nose()) < .13 * span
                && error(base.mouthLeft(), other.mouthLeft()) < .17 * span
                && error(base.mouthRight(), other.mouthRight()) < .17 * span;
    }

    private double error(Point p, Point q) {
        return Math.hypot(a * p.x() - b * p.y() + tx - q.x(), b * p.x() + a * p.y() + ty - q.y());
    }

    record Match(double dx, double dy, double confidence, double detail) {
        static final Match NONE = new Match(0, 0, 0, 1);
    }

    /** Interpolate the motion field, never carry texture across a rejected node. */
    final class Grid {
        private final Match[] nodes = new Match[columns * (Math.ceilDiv(height, step) + 1)];

        Grid(PortraitFace f) {
            double margin = f.span() * 2.2 + step;
            for (int i = 0; i < nodes.length; i++) {
                int x = i % columns * step, y = i / columns * step;
                nodes[i] = Math.abs(x - f.nose().x()) < margin && Math.abs(y - f.nose().y()) < margin
                        ? match(x, y) : Match.NONE;
            }
        }

        Match at(double x, double y) {
            double u = x / step, v = y / step;
            int k = (int) u + columns * (int) v;
            return mix(mix(nodes[k], nodes[k + 1], u - (int) u),
                    mix(nodes[k + columns], nodes[k + columns + 1], u - (int) u), v - (int) v);
        }

        private Match mix(Match p, Match q, double f) {
            double c = (1 - f) * p.confidence + f * q.confidence;
            if (c < .001) return Match.NONE;
            double t = f * q.confidence / c;
            return new Match(p.dx + t * (q.dx - p.dx), p.dy + t * (q.dy - p.dy), c,
                    p.detail + t * (q.detail - p.detail));
        }
    }

    private Match match(int x, int y) {
        int dx = (int) Math.round((a - 1) * x - b * y + tx);
        int dy = (int) Math.round(b * x + (a - 1) * y + ty);
        int radius = Math.max(2, step / 3);
        double best = loss(x, y, dx, dy);
        for (int stride = Integer.highestOneBit(radius); stride > 0; stride /= 2) {
            int ox = dx, oy = dy;
            for (int i = -1; i <= 1; i++) {
                for (int j = -1; j <= 1; j++) {
                    if (i == 0 && j == 0) continue;
                    int u = ox + i * stride, v = oy + j * stride;
                    double error = loss(x, y, u, v);
                    if (error < best) {
                        best = error;
                        dx = u;
                        dy = v;
                    }
                }
            }
        }
        // Face landmarks can jitter by several pixels even on a tripod. Check the
        // small-displacement hypothesis independently of the coarse search.
        for (int u = -1; u <= 1; u++) {
            for (int v = -1; v <= 1; v++) {
                double error = loss(x, y, u, v);
                if (error < best) {
                    dx = u;
                    dy = v;
                    best = error;
                }
            }
        }
        if (best >= 14) return Match.NONE;
        double sx = refine(loss(x, y, dx - 1, dy), best, loss(x, y, dx + 1, dy));
        double sy = refine(loss(x, y, dx, dy - 1), best, loss(x, y, dx, dy + 1));
        double ratio = (detail(source, x + dx, y + dy) + 2) / (detail(reference, x, y) + 2);
        // Favour a well matched sharper patch and exclude strongly defocused sources.
        return new Match(dx + sx, dy + sy, Math.clamp((14 - best) / 9, 0, 1)
                * Math.clamp((ratio - .55) / .35, 0, 1), Math.clamp(ratio, .5, 2));
    }

    private static double refine(double lo, double mid, double hi) {
        if (mid == 0 || lo == 255 || hi == 255 || mid > Math.min(lo, hi)) return 0;
        double curvature = lo + hi - 2 * mid;
        return curvature > .25 ? Math.clamp(.5 * (lo - hi) / curvature, -.5, .5) : 0;
    }

    private double loss(int x, int y, int dx, int dy) {
        int r = Math.max(1, step / 8), margin = 4 * r + 1;
        if (Math.min(x, x + dx) < margin || Math.min(y, y + dy) < margin
                || Math.max(x, x + dx) >= width - margin || Math.max(y, y + dy) >= height - margin) return 255;
        int sum = 0;
        for (int j = -4; j <= 4; j++) {
            int k = (y + r * j) * width + x;
            for (int i = k - 4 * r; i <= k + 4 * r; i += r) {
                sum += Math.abs(grey(reference[i]) - grey(source[i + width * dy + dx]));
            }
        }
        return sum / 81.0;
    }

    private double detail(int[] pixels, int x, int y) {
        int sum = 0, r = Math.max(1, step / 8);
        for (int j = -4; j <= 4; j++) {
            int k = (y + r * j) * width + x;
            for (int i = k - 4 * r; i <= k + 4 * r; i += r) {
                sum += Math.abs(grey(pixels[i + 1]) - grey(pixels[i - 1]))
                        + Math.abs(grey(pixels[i + width]) - grey(pixels[i - width]));
            }
        }
        return sum / 81.0;
    }
}
