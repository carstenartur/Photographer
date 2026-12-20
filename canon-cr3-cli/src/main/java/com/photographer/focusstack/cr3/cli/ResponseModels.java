package com.photographer.focusstack.cr3.cli;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Compare one controlled variable at a time. Never deploy a model from its training score. */
final class ResponseModels {
    private ResponseModels() {}
    record Point(double x, double y) {}
    record Fit(String basis, double intercept, double slope) {
        double predict(double x) { return intercept + slope*transform(basis,x); }
    }
    record Report(String relation, Fit selected, double baselineTestRmse, double selectedTestRmse,
                  boolean improved, double minX, double maxX) {}

    static Report read(Path file, String relation) throws IOException {
        if (!Set.of("iso-noise","shutter-signal","aperture-sharpness","focus-plane",
                "focal-falloff","preview-raw").contains(relation)) throw new IllegalArgumentException("Unknown relation");
        List<Point> train = new ArrayList<>(), validation = new ArrayList<>(), test = new ArrayList<>();
        for (String line : Files.readAllLines(file)) {
            if (line.isBlank() || line.startsWith("#")) continue;
            var parts = line.split("\t");
            if (parts.length != 3) throw new IllegalArgumentException("Expected split, x and y");
            var point = new Point(Double.parseDouble(parts[1]),Double.parseDouble(parts[2]));
            if (!Double.isFinite(point.x) || !Double.isFinite(point.y)) throw new IllegalArgumentException("Nonfinite observation");
            switch (parts[0]) {
                case "train" -> train.add(point);
                case "validation" -> validation.add(point);
                case "test" -> test.add(point);
                default -> throw new IllegalArgumentException("Unknown split");
            }
        }
        if (train.size() < 4 || validation.size() < 2 || test.size() < 2) throw new IllegalArgumentException("Need 4/2/2 samples");
        double min = train.stream().mapToDouble(Point::x).min().orElseThrow();
        double max = train.stream().mapToDouble(Point::x).max().orElseThrow();
        if (min == max || java.util.stream.Stream.concat(validation.stream(),test.stream())
                .anyMatch(p -> p.x < min || p.x > max)) throw new IllegalArgumentException("Invalid range or extrapolation");
        var baseline = fit(train,"linear");
        var winner = baseline;
        for (var basis : List.of("square","sqrt","log","reciprocal")) {
            if (min <= 0 && !basis.equals("square")) continue;
            var candidate = fit(train,basis);
            if (rmse(candidate,validation) < rmse(winner,validation)) winner = candidate;
        }
        double initial = rmse(baseline,test), finalError = rmse(winner,test);
        if (!Double.isFinite(initial+finalError)) throw new IllegalArgumentException("Unstable fit");
        return new Report(relation,winner,initial,finalError,finalError < initial,min,max);
    }

    private static double transform(String basis, double x) {
        return switch (basis) {
            case "square" -> x*x;
            case "sqrt" -> Math.sqrt(x);
            case "log" -> Math.log(x);
            case "reciprocal" -> 1/x;
            default -> x;
        };
    }

    private static Fit fit(List<Point> points, String basis) {
        double mx = 0, my = 0, xx = 0, xy = 0;
        int n = 0;
        for (var p : points) {
            double x = transform(basis,p.x);
            double dx = x-mx;
            mx += dx/++n;
            my += (p.y-my)/n;
            xx += dx*(x-mx);
            xy += dx*(p.y-my);
        }
        double slope = xx > 0 ? xy/xx : 0;
        return new Fit(basis,my-slope*mx,slope);
    }

    private static double rmse(Fit model, List<Point> data) {
        double sum = 0;
        for (var p : data) sum += Math.pow(model.predict(p.x)-p.y,2);
        return Math.sqrt(sum/data.size());
    }
}
