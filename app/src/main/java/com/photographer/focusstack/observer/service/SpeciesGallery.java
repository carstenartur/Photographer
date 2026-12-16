package com.photographer.focusstack.observer.service;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/** Example-based classification for one fixed observation site. No paths come from a request. */
final class SpeciesGallery {
    private final Map<String, List<double[]>> samples = new TreeMap<>();

    static SpeciesGallery configured() {
        String root = System.getenv("PHOTOGRAPHER_BIRD_EXAMPLES");
        if (root == null || root.isBlank()) return new SpeciesGallery();
        try {
            return new SpeciesGallery(Path.of(root));
        } catch (IOException | UncheckedIOException | IllegalArgumentException error) {
            System.getLogger(SpeciesGallery.class.getName()).log(System.Logger.Level.WARNING,
                    "Unable to load local bird examples. Species filters are unavailable.");
            return new SpeciesGallery();
        }
    }

    private SpeciesGallery() {}

    SpeciesGallery(Path root) throws IOException {
        try (var dirs = Files.list(root)) {
            for (var dir : dirs.filter(p -> Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)).limit(65).toList()) {
                var vectors = new ArrayList<double[]>();
                try (var files = Files.list(dir)) {
                    for (var file : files.filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS))
                            .filter(p -> p.toString().toLowerCase(Locale.ROOT).matches(".*[.](png|jpg|jpeg)"))
                            .limit(33).toList()) {
                        if (vectors.size() == 32 || Files.size(file) > BirdFrameAnalyzer.MAX_FRAME_BYTES) {
                            throw new IOException("Bird example limit exceeded");
                        }
                        vectors.add(describe(BirdFrameAnalyzer.decode(Files.readAllBytes(file))));
                    }
                }
                if (vectors.size() < 2 || samples.size() >= 64) throw new IOException("Invalid species gallery");
                samples.put(dir.getFileName().toString(), List.copyOf(vectors));
            }
        }
    }

    void validate(String target) {
        if (!target.isEmpty() && (samples.size() < 2 || !samples.containsKey(target))) {
            throw new IllegalArgumentException("Unknown species. Configure at least two local species and use an exact folder name.");
        }
    }

    String classify(BufferedImage crop) {
        if (crop.getWidth() < 16 || crop.getHeight() < 16) return "";
        double[] features = describe(crop);
        double best = Double.POSITIVE_INFINITY, runner = best;
        String label = "";
        for (var entry : samples.entrySet()) {
            double first = Double.POSITIVE_INFINITY, second = first;
            for (var example : entry.getValue()) {
                double distance = 0;
                for (int i = 0; i < features.length; i++) distance += Math.abs(features[i] - example[i]);
                if (distance < first) {
                    second = first;
                    first = distance;
                } else second = Math.min(second, distance);
            }
            double score = (first + second) / 2;
            if (score < best) {
                runner = best;
                best = score;
                label = entry.getKey();
            } else runner = Math.min(runner, score);
        }
        return runner < Double.POSITIVE_INFINITY && best < .75 && best < .75 * runner ? label : "";
    }

    // Spatial colour histograms. Sample the inner crop to reduce background influence.
    private static double[] describe(BufferedImage image) {
        var histogram = new double[4 * 64];
        for (int y = 0; y < 32; y++) {
            for (int x = 0; x < 32; x++) {
                int rgb = image.getRGB((x + 4) * image.getWidth() / 40, (y + 4) * image.getHeight() / 40);
                int bin = (rgb >> 18 & 48) | (rgb >> 12 & 12) | (rgb >> 6 & 3);
                histogram[(y / 16 * 2 + x / 16) * 64 + bin] += 1. / 1024;
            }
        }
        return histogram;
    }
}
