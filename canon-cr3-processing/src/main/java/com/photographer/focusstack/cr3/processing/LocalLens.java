package com.photographer.focusstack.cr3.processing;

import java.util.List;
import java.util.NavigableMap;
import java.util.Optional;
import java.util.TreeMap;
import org.w3c.dom.Element;

/** LF1. Use exact knots or the validated two-sample focal interpolation. */
record LocalLens(LensfunCatalog.Body body, String id, NavigableMap<Double, Terms> geometry,
                 NavigableMap<Double, Terms> chromatic, NavigableMap<Exposure, NavigableMap<Double, Terms>> shading) {
    private record Exposure(double fNumber, double distance) implements Comparable<Exposure> {
        @Override public int compareTo(Exposure other) {
            int order = Double.compare(fNumber, other.fNumber);
            return order == 0 ? Double.compare(distance, other.distance) : order;
        }
    }

    private record Terms(double x, double y, double z) {
        static final Terms ZERO = new Terms(0, 0, 0);
        static final Terms UNIT = new Terms(1, 1, 0);
        Terms blend(Terms b, double t) {
            return new Terms(x + t * (b.x - x), y + t * (b.y - y), z + t * (b.z - z));
        }
    }

    static LocalLens parse(LensfunCatalog.Body body, String id, Element calibration, List<String> messages) {
        var lens = new LocalLens(body, id, new TreeMap<>(), new TreeMap<>(), new TreeMap<>());
        for (var row : LensfunCatalog.children(calibration)) {
            String type = row.getTagName() + "/" + row.getAttribute("model");
            switch (type) {
                case "distortion/ptlens" -> {
                    var d = terms(row, "a", "b", "c");
                    if (Math.abs(d.x) > 2 || Math.abs(d.y) > 2 || Math.abs(d.z) > 2
                            || 1 - d.x - d.y - d.z <= 0) {
                        throw new IllegalArgumentException("Invalid PTLens center for " + id);
                    }
                    put(lens.geometry, row, d);
                }
                case "tca/linear" -> {
                    double red = positive(row, "kr"), blue = positive(row, "kb");
                    if (Math.abs(red - 1) > .1 || Math.abs(blue - 1) > .1) {
                        throw new IllegalArgumentException("Invalid TCA scale for " + id);
                    }
                    put(lens.chromatic, row, new Terms(red, blue, 0));
                }
                case "vignetting/pa" -> {
                    var key = new Exposure(positive(row, "aperture"), positive(row, "distance"));
                    put(lens.shading.computeIfAbsent(key, k -> new TreeMap<>()), row, terms(row, "k1", "k2", "k3"));
                }
                default -> {
                    String warning = "Unsupported " + type + " for " + id;
                    if (!messages.contains(warning)) messages.add(warning);
                }
            }
        }
        return lens;
    }

    private static void put(NavigableMap<Double, Terms> map, Element row, Terms terms) {
        if (map.put(positive(row, "focal"), terms) != null) {
            throw new IllegalArgumentException("Duplicate Lensfun calibration knot");
        }
    }

    private static Terms terms(Element row, String x, String y, String z) {
        return new Terms(number(row, x), number(row, y), number(row, z));
    }

    private static double positive(Element row, String key) {
        double n = number(row, key);
        if (n <= 0) throw new IllegalArgumentException("Expected positive " + key);
        return n;
    }

    private static double number(Element row, String key) {
        double n = Double.parseDouble(row.getAttribute(key));
        if (!Double.isFinite(n) || Math.abs(n) > 1e6) throw new IllegalArgumentException("Invalid " + key);
        return n;
    }

    Optional<LensSource.Match> match(LensSource.Capture c) {
        double f = c.focal();
        var d = sample(geometry, f, Model.PTLENS);
        var t = sample(chromatic, f, Model.LINEAR);
        var plane = shading.get(new Exposure(c.aperture(), c.metres()));
        var v = plane == null ? null : sample(plane, f, Model.PA);
        if (d == null && t == null && v == null) return Optional.empty();
        if (d == null) d = Terms.ZERO;
        if (t == null) t = Terms.UNIT;
        if (v == null) v = Terms.ZERO;
        double scale = (c.height() - 1) * Math.sqrt(3.25) / Math.hypot(c.width() - 1, c.height() - 1);
        var correction = new OpticalCorrection(d.x, d.y, d.z, t.x, t.y, v.x, v.y, v.z, scale);
        return Optional.of(new LensSource.Match(id, correction));
    }

    private enum Model { PTLENS, LINEAR, PA }

    private static Terms sample(NavigableMap<Double, Terms> map, double f, Model model) {
        var exact = map.get(f);
        if (exact != null || map.size() != 2 || f < map.firstKey() || f > map.lastKey()) return exact;
        double t = (f - map.firstKey()) / (map.lastKey() - map.firstKey());
        double weight = switch (model) {
            case PTLENS -> t * map.lastKey() / f;
            case LINEAR -> t;
            case PA -> 1 / (1 + Math.pow((1 - t) / t, 3.5));
        };
        return map.firstEntry().getValue().blend(map.lastEntry().getValue(), weight);
    }
}
