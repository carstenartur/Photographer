package com.photographer.focusstack.cr3.processing;

import jdk.incubator.vector.DoubleVector;

/** Four reflected image sites, preserving scalar rounding at every interpolation step. */
final class OpticalVectors implements OpticalCorrection.MirrorKernel {
    private static DoubleVector lanes(double a, double b, double c, double d) {
        return DoubleVector.broadcast(DoubleVector.SPECIES_256, a).withLane(1, b).withLane(2, c).withLane(3, d);
    }

    private static DoubleVector line(double[] src, int a, int b, int c, int d, DoubleVector x) {
        var left = lanes(src[a], src[b], src[c], src[d]);
        var right = lanes(src[a + 1], src[b - 1], src[c + 1], src[d - 1]);
        return left.add(x.mul(right.sub(left)));
    }

    @Override
    public void interpolate(double[] src, int a, int b, int c, int d, int stride,
                            double fx, double gx, double fy, double gy, short[] out,
                            int top, int bottom, int left, int right) {
        var x = lanes(fx, gx, fx, gx);
        var upper = line(src, a, b, c, d, x);
        var lower = line(src, a + stride, b + stride, c - stride, d - stride, x);
        var rgb = upper.add(lanes(fy, fy, gy, gy).mul(lower.sub(upper))).div(65535.0);
        out[top + left] = Srgb16Encoder.encode(rgb.lane(0));
        out[top + right] = Srgb16Encoder.encode(rgb.lane(1));
        out[bottom + left] = Srgb16Encoder.encode(rgb.lane(2));
        out[bottom + right] = Srgb16Encoder.encode(rgb.lane(3));
    }
}
