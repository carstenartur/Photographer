package com.photographer.focusstack.analysis.service;

import java.util.List;

/** Axial distance in metres, calibrated for the exact ordered capture sequence. */
public final class MetricDepth {
    private MetricDepth() {}

    public record Calibration(String profile, List<Double> metres, double errorMetres) {
        public Calibration {
            metres = List.copyOf(metres);
            if (profile.isBlank() || metres.size() < 2 || !Double.isFinite(errorMetres) || errorMetres < 0) {
                throw new IllegalArgumentException("Invalid calibration");
            }
            boolean ascending = metres.get(1) > metres.getFirst();
            double previous = ascending ? 0 : Double.POSITIVE_INFINITY;
            for (double z : metres) {
                if (!Double.isFinite(z) || z <= errorMetres || (ascending ? z <= previous : z >= previous)) {
                    throw new IllegalArgumentException("Expected strictly monotonic positive distances");
                }
                previous = z;
            }
        }

        private double distance(double plane) {
            int left = Math.min((int) plane - 1, metres.size() - 2);
            double t = plane - 1 - left;
            return (1 - t) * metres.get(left) + t * metres.get(left + 1);
        }
    }

    public record Point(double x, double y, double z) {}

    /** Row-major maps. NaN marks unmeasured pixels in every channel. */
    public record Map(int width, int height, double[] z, double[] lower, double[] upper) {
        public Point project(int x, int y, double fx, double fy, double cx, double cy) {
            if (x < 0 || y < 0 || x >= width || y >= height || !(fx > 0 && fy > 0)
                    || !Double.isFinite(fx + fy) || !Double.isFinite(cx) || !Double.isFinite(cy)) {
                throw new IllegalArgumentException("Invalid projection");
            }
            double depth = z[y * width + x];
            if (!Double.isFinite(depth)) throw new IllegalArgumentException("Unmeasured pixel");
            return new Point((x - cx) * depth / fx, (y - cy) * depth / fy, depth);
        }
    }

    public static Map convert(Calibration calibration, String profile, int width, int height,
                              float[] planes, float[] confidence, double planeError) {
        if (!calibration.profile().equals(profile) || width <= 0 || height <= 0
                || Math.multiplyExact(width, height) != planes.length || planes.length != confidence.length
                || !Double.isFinite(planeError) || planeError < 0) {
            throw new IllegalArgumentException("Check calibration, dimensions and empirical error");
        }
        double[] z = new double[planes.length];
        double[] lower = new double[z.length];
        double[] upper = new double[z.length];
        for (int i = 0; i < z.length; i++) {
            double p = planes[i];
            if (!(confidence[i] >= DepthRefocus.MIN_CONFIDENCE && confidence[i] <= 1
                    && p - planeError >= 1 && p + planeError <= calibration.metres().size())) {
                z[i] = lower[i] = upper[i] = Double.NaN;
                continue;
            }
            z[i] = calibration.distance(p);
            double a = calibration.distance(p - planeError);
            double b = calibration.distance(p + planeError);
            lower[i] = Math.min(a, b) - calibration.errorMetres();
            upper[i] = Math.max(a, b) + calibration.errorMetres();
        }
        return new Map(width, height, z, lower, upper);
    }
}
