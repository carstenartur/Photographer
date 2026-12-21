package com.photographer.focusstack.cr3.cli;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

/** One profile per camera setup and ISO. Invalid or incomplete sweeps never become defaults. */
record SensorCalibration(String model, int iso, double aperture, int bits, Channel[] channels) {
    record Channel(double readVariance, double shotSlope, double saturation, double lastLinearSeconds,
                   double dynamicRangeEv, double validationRmse, double baselineRmse) {
        double noise(double signal) {
            return Math.sqrt(readVariance + shotSlope * Math.max(0, signal));
        }
    }

    record Point(double time, double signal, double variance) {}

    static SensorCalibration fit(Path manifest) throws Exception {
        var sweep = new Sweep();
        var seen = new HashSet<Path>();
        for (var line : Files.readAllLines(manifest)) {
            if (line.isBlank() || line.startsWith("#")) continue;
            var fields = line.split("\t");
            boolean dark = sweep.empty();
            if (fields.length != 3 || !fields[0].equals(dark ? "dark" : "flat")) {
                throw new IllegalArgumentException("Expected dark pair then flat pairs in increasing shutter time");
            }
            Path a = manifest.resolveSibling(fields[1]).toRealPath();
            Path b = manifest.resolveSibling(fields[2]).toRealPath();
            if (!seen.add(a) || !seen.add(b)) throw new IllegalArgumentException("Repeated calibration frame");
            sweep.add(SensorSample.read(a), SensorSample.read(b));
        }
        return sweep.finish();
    }

    static final class Sweep {
        private final List<List<Point>> series = new ArrayList<>();
        private String model;
        private double aperture;
        private int iso, depth;

        Sweep() {
            for (int c = 0; c < 4; c++) series.add(new ArrayList<>());
        }

        boolean empty() { return series.getFirst().isEmpty(); }

        void add(SensorSample first, SensorSample second) {
            var pair = first.pair(second);
            boolean dark = empty();
            if (dark) {
                model = first.model();
                iso = first.iso();
                aperture = first.aperture();
                depth = first.raw().image().bitDepth();
            }
            if (!first.model().equals(model) || first.iso() != iso || first.aperture() != aperture
                    || first.raw().image().bitDepth() != depth) throw new IllegalArgumentException("Mixed setups");
            for (int c = 0; c < 4; c++) {
                if (pair.spatialSigma()[c] > Math.max(4*Math.sqrt(pair.variance()[c]), .12*Math.abs(pair.signal()[c]))) {
                    throw new IllegalArgumentException("Need a uniform target, excessive spatial variation");
                }
                if (Math.abs(pair.drift()[c]) > Math.max(2, pair.signal()[c] * .02)) {
                    throw new IllegalArgumentException("Pair drift exceeds 2% or two codes");
                }
                series.get(c).add(new Point(dark ? 0 : first.seconds(), pair.signal()[c], pair.variance()[c]));
            }
        }

        SensorCalibration finish() {
            var result = new Channel[4];
            for (int c = 0; c < 4; c++) result[c] = fitSite(series.get(c));
            return new SensorCalibration(model, iso, aperture, depth, result);
        }
    }

    static Channel fitSite(List<Point> series) {
        if (series.size() < 7) throw new IllegalArgumentException("Need a dark pair and at least six flat pairs");
        double read = series.getFirst().variance();
        double sigma = Math.sqrt(read);
        if (!(sigma > 0) || Math.abs(series.getFirst().signal()) > Math.max(5*sigma, 4)) {
            throw new IllegalArgumentException("Unusable dark reference");
        }
        var linear = new ArrayList<Point>();
        double rate = 0, previous = 0;
        boolean nonlinear = false;
        for (int i = 1; i < series.size(); i++) {
            var p = series.get(i);
            if (!(p.time() > series.get(i-1).time()) || p.signal() < previous * .97) {
                throw new IllegalArgumentException("Non-monotone exposure series");
            }
            previous = p.signal();
            if (p.signal() < 10*sigma) continue;
            if (rate == 0) rate = p.signal()/p.time();
            if (Math.abs(p.signal()/(rate*p.time()) - 1) > .05) nonlinear = true;
            if (!nonlinear) linear.add(p);
        }
        var end = series.getLast();
        var prior = series.get(series.size()-2);
        if (!nonlinear || linear.size() < 4 || end.time() < 1.25*prior.time()
                || Math.abs(end.signal()/prior.signal()-1) > .02 || end.signal() <= 10*sigma) {
            throw new IllegalArgumentException("Need four linear levels and a confirmed saturation plateau");
        }
        double ceiling = (end.signal()+prior.signal())/2;
        return fitNoise(linear, read, ceiling);
    }

    // Leave out entire exposure levels. Retain the read-only model unless prediction improves.
    private static Channel fitNoise(List<Point> levels, double read, double ceiling) {
        double xy = 0, xx = 0, error = 0, base = 0;
        for (var p : levels) {
            xy += p.signal() * (p.variance() - read);
            xx += p.signal() * p.signal();
        }
        for (var p : levels) {
            double diff = p.variance() - read;
            double slope = Math.max(0, (xy-p.signal()*diff)/(xx-p.signal()*p.signal()));
            double residual = diff - slope*p.signal();
            error += residual*residual;
            base += diff*diff;
        }
        return new Channel(read, error < base ? Math.max(0,xy/xx) : 0, ceiling,
                levels.getLast().time(), Math.log(ceiling/Math.sqrt(read))/Math.log(2),
                Math.sqrt(error/levels.size()), Math.sqrt(base/levels.size()));
    }

    void check(SensorSample frame) {
        if (!frame.model().equals(model) || frame.iso() != iso || aperture != frame.aperture()
                || frame.raw().image().bitDepth() != bits || channels == null || channels.length != 4) {
            throw new IllegalArgumentException("Sensor profile does not match model, ISO, aperture or depth");
        }
        for (var c : channels) {
            if (c == null || !(c.readVariance > 0 && c.shotSlope >= 0 && c.saturation > 0
                    && c.saturation <= frame.raw().image().maxValue() && Double.isFinite(c.noise(c.saturation)))) {
                throw new IllegalArgumentException("Invalid sensor profile");
            }
        }
    }
}
