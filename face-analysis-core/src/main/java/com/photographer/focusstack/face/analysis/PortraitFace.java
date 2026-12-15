package com.photographer.focusstack.face.analysis;

import java.awt.image.BufferedImage;

/** Five image-space landmarks. Left and right mean as seen in the photograph. */
public record PortraitFace(Point left, Point right, Point nose, Point mouthLeft, Point mouthRight) {
    public record Point(double x, double y) {
        double distance(Point p) { return Math.hypot(x - p.x, y - p.y); }
    }

    public double span() { return left.distance(right); }

    public boolean usable(int width, int height) {
        double d = span();
        for (Point p : new Point[]{left, right, nose, mouthLeft, mouthRight}) {
            if (!(p.x >= 0 && p.x < width && p.y >= 0 && p.y < height)) return false;
        }
        double center = (left.x + right.x) * .5;
        double down = nose.y - (left.y + right.y) * .5;
        return d >= 32 && right.x - left.x > .90 * d && Math.abs(center - nose.x) < .36 * d
                && down > .15 * d && down < 1.1 * d && mouthRight.x - mouthLeft.x > .32 * d
                && Math.min(mouthLeft.y, mouthRight.y) > nose.y;
    }

    /** Prefer the weaker of the two eyes. This is a sharpness heuristic, not a blink detector. */
    public double score(BufferedImage image) {
        return Math.min(eyeScore(image, left), eyeScore(image, right));
    }

    private double eyeScore(BufferedImage image, Point eye) {
        int step = Math.max(1, (int) (span() / 120));
        int rx = (int) (.24 * span()), ry = (int) (.16 * span());
        double total = 0;
        int n = 0;
        for (int y = Math.max(step, (int) eye.y - ry); y <= Math.min(image.getHeight() - 1 - step, (int) eye.y + ry); y += step) {
            for (int x = Math.max(step, (int) eye.x - rx); x <= Math.min(image.getWidth() - 1 - step, (int) eye.x + rx); x += step) {
                int dx = grey(image.getRGB(x + step, y)) - grey(image.getRGB(x - step, y));
                int dy = grey(image.getRGB(x, y + step)) - grey(image.getRGB(x, y - step));
                total += Math.min(16384, dx * dx + dy * dy);
                n++;
            }
        }
        return total / Math.max(1, n);
    }

    static int grey(int rgb) {
        return (54 * (rgb >> 16 & 255) + 183 * (rgb >> 8 & 255) + 19 * (rgb & 255) + 128) >> 8;
    }

    /** Feathered face support in eye-line coordinates. Zero means copy the reference exactly. */
    static final class Mask {
        private final double cx, cy, u, v, mx, my, lipWidth;

        Mask(PortraitFace f) {
            cx = (f.left.x + f.right.x) / 2;
            cy = (f.left.y + f.right.y) / 2;
            double norm = 1 / (f.span() * f.span());
            u = (f.right.x - f.left.x) * norm;
            v = (f.right.y - f.left.y) * norm;
            double x = (f.mouthLeft.x + f.mouthRight.x) / 2 - cx;
            double y = (f.mouthLeft.y + f.mouthRight.y) / 2 - cy;
            mx = x * u + y * v;
            my = y * u - x * v;
            lipWidth = Math.max(.69, .5 * f.mouthLeft.distance(f.mouthRight) / f.span() + .27);
        }

        double weight(double x, double y) {
            double a = (x - cx) * u + (y - cy) * v;
            double b = (y - cy) * u - (x - cx) * v;
            double face = Math.clamp((1 - square(a / 1.16) - square((b - .25) / 1.52)) * 3.5, 0, 1);
            if (face == 0) return 0;
            double eye = square((Math.abs(a) - .50) / .48) + square(b / .32);
            double lip = square((a - mx) / lipWidth) + square((b - my) / .39);
            return face * Math.clamp((Math.min(eye, lip) - 1) * 1.5, 0, 1);
        }

        private static double square(double v) { return v * v; }
    }
}
