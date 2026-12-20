package com.photographer.focusstack.cr3.processing;

/** Platform-neutral coefficients and valid-field solver shared by Java and Wasm. */
public record OpticalModel(double a, double b, double c, double redScale, double blueScale,
                                double k1, double k2, double k3, double radiusScale) {
    /** Original short-side normalization for the packaged profiles. */
    public OpticalModel(double a, double b, double c, double redScale, double blueScale,
                             double k1, double k2, double k3) {
        this(a, b, c, redScale, blueScale, k1, k2, k3, 1);
    }

    public OpticalModel {
        if (!Double.isFinite(radiusScale) || radiusScale <= 0 || !Double.isFinite(a) || !Double.isFinite(b) || !Double.isFinite(c)
                || !Double.isFinite(k1) || !Double.isFinite(k2) || !Double.isFinite(k3)
                || !Double.isFinite(redScale) || redScale <= 0
                || !Double.isFinite(blueScale) || blueScale <= 0) {
            throw new IllegalArgumentException("Invalid radial lens coefficients");
        }
    }

    public double crop(int width, int height) {
        return new Grid(width, height, 1).cropScale();
    }

    double distortionScale(double r) {
        r *= radiusScale;
        return ((a * r + b) * r + c) * r + (1 - a - b - c);
    }

    double attenuation(double rSquared) {
        return 1 + rSquared * (k1 + rSquared * (k2 + rSquared * k3));
    }

    class Grid {
        static final int INTERVALS = 16384;
        final int width, height;
        final double cx, cy, diagonal, shortRadius;
        final double[] xSquare, ySquare;
        final double[] geometry = new double[INTERVALS + 2], gain = new double[INTERVALS + 2];
        final double validSourceRadius, validTargetRadius;

        Grid(int width, int height, double shadingStrength) {
            this.width = width;
            this.height = height;
            cx = (width - 1) * 0.5;
            cy = (height - 1) * 0.5;
            diagonal = Math.hypot(cx, cy);
            shortRadius = Math.min(cx, cy);
            xSquare = axis(width, cx, diagonal);
            ySquare = axis(height, cy, diagonal);
            // A polynomial calibrated for the visible image circle may cross zero before
            // reaching the extreme RAW corner. Use its continuous center branch only.
            int lastPositive = 0, lastIncreasing = 0;
            double previousRadius = -1;
            for (int i = 0; i <= INTERVALS; i++) {
                double t = (double) i / INTERVALS;
                double illumination = attenuation(t);
                if (illumination > 0 && i <= lastPositive + 1) {
                    gain[i] = 1 + shadingStrength * (1 / illumination - 1);
                    lastPositive = i;
                }
                double r = Math.sqrt(t) * diagonal / shortRadius;
                double sourceRadius = r * distortionScale(r);
                if (sourceRadius > previousRadius && i <= lastIncreasing + 1) {
                    lastIncreasing = i;
                }
                previousRadius = sourceRadius;
            }
            validSourceRadius = diagonal * Math.sqrt((double) lastPositive / INTERVALS);
            validTargetRadius = diagonal * Math.sqrt((double) lastIncreasing / INTERVALS);
            double crop = cropScale();
            for (int i = 0; i <= INTERVALS; i++) {
                double r = crop * diagonal / shortRadius * Math.sqrt((double) i / INTERVALS);
                geometry[i] = crop * distortionScale(r);
            }
            gain[INTERVALS + 1] = gain[INTERVALS];
            geometry[INTERVALS + 1] = geometry[INTERVALS];
        }

        private double[] axis(int size, double center, double halfDiagonal) {
            double[] values = new double[size];
            for (int i = 0; i < size; i++) {
                double radius = (i - center) / halfDiagonal;
                values[i] = radius * radius * INTERVALS;
            }
            return values;
        }

        private double cropScale() {
            // The center slope of the backward PTLens map is d = 1-a-b-c. When d > 1,
            // an output pixel at native scale spans more than one source pixel near the
            // center and shrinks the subject. Preserve that detail, then check the borders.
            double upper = Math.min(1, 1 / distortionScale(0));
            if (upper <= 0) throw new IllegalArgumentException("Lens calibration folds at its center");
            if (fits(upper)) return upper;
            double low = 0, high = upper;
            for (int i = 0; i < 32; i++) {
                double mid = (low + high) * 0.5;
                if (fits(mid)) low = mid;
                else high = mid;
            }
            if (low == 0) throw new IllegalArgumentException("Lens calibration has no valid image field");
            return low;
        }

        private boolean fits(double crop) {
            if (crop * diagonal > validTargetRadius) return false;
            // On the monotone radial branch the extrema of each coordinate lie on
            // the perimeter. Axis symmetry reduces the check to two half edges.
            double outerBand = Math.max(1, Math.max(redScale, blueScale));
            for (int x = width / 2; x < width; x++) {
                if (!fitsPoint(x - cx, cy, crop, outerBand)) return false;
            }
            for (int y = height / 2; y < height; y++) {
                if (!fitsPoint(cx, y - cy, crop, outerBand)) return false;
            }
            return true;
        }

        private boolean fitsPoint(double dx, double dy, double crop, double outerBand) {
            double r = Math.hypot(dx, dy) * crop / shortRadius;
            double scale = crop * distortionScale(r) * outerBand;
            double x = dx * scale, y = dy * scale;
            return scale > 0 && x <= cx && y <= cy && (validSourceRadius == diagonal
                    || Math.hypot(Math.ceil(cx + x) - cx, Math.ceil(cy + y) - cy) <= validSourceRadius);
        }

    }
}
