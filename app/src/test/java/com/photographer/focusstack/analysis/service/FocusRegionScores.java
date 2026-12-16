package com.photographer.focusstack.analysis.service;

import com.photographer.focusstack.analysis.service.FocusStudy.Box;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.imageio.ImageIO;

/** Descriptive image statistics for the registered crops. No reader labels are used. */
final class FocusRegionScores {
    record Region(int region, Box box, double meanGradient, double bestSourceGradient,
                  Double gradientRatio, int suspectedDoublePixels) {}
    record Render(String mode, String selection, boolean fallback, List<Integer> indices,
                  String outputSha256, List<Region> regions) {}
    record Report(List<String> inputSha256, List<Render> renders, int unevaluableComparisons) {}

    private FocusRegionScores() {}

    static void write(FocusBenchmarkPlan plan, Path dir, FocusBenchmark.Report benchmark) throws Exception {
        var boxes = plan.regions();
        double[] best = new double[boxes.size()];
        var anchors = new ArrayList<List<int[]>>();
        for (int i = 0; i < plan.frames().size(); i++) {
            var image = ImageIO.read(FocusBenchmarkPlan.image(dir.resolve("frames"), i).toFile());
            var crops = new ArrayList<int[]>();
            for (int j = 0; j < boxes.size(); j++) {
                var box = boxes.get(j);
                int[] rgb = extract(image, box);
                crops.add(rgb);
                best[j] = Math.max(best[j], gradient(rgb, box.width()));
            }
            anchors.add(crops);
        }
        var renders = new ArrayList<Render>();
        int missing = 0;
        for (var mode : List.of(FocusFusion.PIXEL, FocusFusion.REGIONAL, FocusFusion.ADAPTIVE)) {
            String prefix = mode == FocusFusion.PIXEL ? "" : mode.name() + "-";
            for (String selection : List.of("full", "SML", "SML_BRACKET")) {
                var method = benchmark.methods().get(selection);
                boolean fallback = method != null && method.decision().selected().isEmpty();
                String key = prefix + "full";
                if (method != null && !fallback) {
                    key = prefix.isEmpty() ? method.outputs().get("selected") : prefix + selection;
                }
                var fusion = benchmark.fusions().get(key);
                var fused = ImageIO.read(dir.resolve(key + ".png").toFile());
                var reference = anchors.get(fusion.frames().getFirst());
                var scores = new ArrayList<Region>();
                for (int j = 0; j < boxes.size(); j++) {
                    var box = boxes.get(j);
                    int[] rgb = extract(fused, box);
                    double score = gradient(rgb, box.width());
                    Double ratio = best[j] == 0 ? null : score / best[j];
                    if (ratio == null) missing++;
                    // The detector mutates only the temporary crop, never the evaluated PNG.
                    int suspects = DoubleContours.correct(reference.get(j), rgb, box.width(), box.height());
                    scores.add(new Region(j, box, score, best[j], ratio, suspects));
                }
                renders.add(new Render(mode.name(), selection, fallback, fusion.frames(), fusion.pngSha256(), scores));
            }
        }
        var hashes = plan.frames().stream().map(FocusBenchmarkPlan.Input::sha256).toList();
        FocusPilot.write(dir.resolve("regions.json"), new Report(hashes, renders, missing));
    }

    private static int[] extract(BufferedImage image, Box box) {
        return image.getRGB(box.x(), box.y(), box.width(), box.height(), null, 0, box.width());
    }

    private static double gradient(int[] rgb, int width) {
        long sum = 0;
        for (int k = 0; k < rgb.length; k++) {
            int value = grey(rgb[k]);
            if (k >= width) sum += Math.abs(value - grey(rgb[k - width]));
            if (k % width != 0) sum += Math.abs(value - grey(rgb[k - 1]));
        }
        return sum / (2. * rgb.length - width - rgb.length / width);
    }

    private static int grey(int rgb) {
        return (54 * (rgb >> 16 & 255) + 183 * (rgb >> 8 & 255) + 19 * (rgb & 255) + 128) >> 8;
    }
}
