package com.photographer.focusstack.analysis.service;

import com.photographer.focusstack.analysis.service.FocusStudy.Box;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.imageio.ImageIO;

/** Generated controls for the offline pilot. The synthetic oracle never enters the decision. */
final class FocusDetailChecks {
    private FocusDetailChecks() {}

    record Advice(List<Boolean> covered, Integer first, String outcome, long elapsedNs) {}
    record Comparison(String scene, Integer expected, Advice tile, Advice detail, Advice vertical) {}
    record Edge(String method, List<Integer> indices, int contrast, double splitScore, double lostContrast) {}

    static Advice replay(List<BufferedImage> frames, Box region, Integer expected) throws Exception {
        return replay(frames, region, expected, ImageJProcessor.LineOrientation.ANY);
    }

    static Advice replay(List<BufferedImage> frames, Box region, Integer expected,
                         ImageJProcessor.LineOrientation orientation) throws Exception {
        var processor = new ImageJProcessor();
        var maps = new ArrayList<FocusStackCoverage.FrameMap>();
        var decisions = new ArrayList<Boolean>();
        Integer first = null;
        long start = System.nanoTime();
        for (var image : frames) {
            var crop = region.extract(image);
            maps.add(processor.coverageMap(FocusReplay.png(crop), 64, orientation));
            var result = FocusStackCoverage.evaluate(maps, FocusScan.THRESHOLD, null, 10_000);
            boolean covered = result.firstCoveredPrefixLength() != null;
            decisions.add(covered);
            if (first == null && covered) first = maps.size();
        }
        long elapsed = System.nanoTime() - start;
        var oracle = new FocusResults.Reference(expected, expected, 0, frames.size());
        String outcome = oracle.compare(first).name();
        return new Advice(decisions, first, outcome, elapsed);
    }

    static void run(FocusStudy study, Path dir) throws Exception {
        var results = new ArrayList<Comparison>();
        for (var scene : study.series()) {
            if (scene.split() != FocusStudy.Split.HELD_OUT) continue;
            var frames = new ArrayList<BufferedImage>();
            for (var frame : scene.frames()) frames.add(ImageIO.read(dir.resolve(frame.file()).toFile()));
            var detail = scene.details().getFirst();
            results.add(compare(scene.id(), frames, scene.crop(), detail));
            if (scene.id().equals("incomplete")) {
                // Texture in the requested region, orthogonal to the specified line pairs.
                var box = detail.box();
                for (int y = box.y(); y < box.y() + box.height(); y++) {
                    for (int x = box.x(); x < box.x() + box.width(); x++) {
                        frames.getFirst().setRGB(x, y, (y % 2) * 0xffffff);
                    }
                }
                results.add(compare("wrong-orientation", frames, scene.crop(), detail));
            }
        }
        FocusPilot.write(dir.resolve("detail-advice.json"), results);
        FocusPilot.write(dir.resolve("edge-controls.json"), edges());
    }

    private static Comparison compare(String id, List<BufferedImage> frames, Box crop,
                                      FocusStudy.Detail detail) throws Exception {
        Integer expected = null;
        for (int i = 0; i < frames.size(); i++) {
            Double contrast = detail.contrast(detail.box().extract(frames.get(i)));
            if (contrast != null && contrast > .9) {
                expected = i + 1;
                break;
            }
        }
        return new Comparison(id, expected, replay(frames, crop, expected), replay(frames, detail.box(), expected),
                replay(frames, detail.box(), expected, ImageJProcessor.LineOrientation.VERTICAL));
    }

    // One sharp edge above a separate line target. The exposure shifts are known exactly.
    private static BufferedImage target(int shift, int radius, int contrast, boolean doubled) {
        var image = new BufferedImage(128, 96, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 96; y++) {
            for (int x = 0; x < 128; x++) {
                int sum = 0;
                for (int j = -radius; j <= radius; j++) {
                    int u = x - shift + j;
                    if (y < 48) sum += u < 64 ? 0 : doubled && u < 68 ? contrast / 2 : contrast;
                    else if (u >= 40 && u < 88 && u % 4 < 2) sum += contrast;
                }
                image.setRGB(x, y, (20 + sum / (2 * radius + 1)) * 0x10101);
            }
        }
        return image;
    }

    private static Edge score(String name, List<Integer> indices, int contrast, BufferedImage image) {
        double[] profile = new double[16];
        for (int x = 0; x < profile.length; x++) profile[x] = new Box(58 + x, 12, 1, 24).mean(image);
        double split = 0;
        for (int i = 1; i < profile.length; i++) {
            for (int j = i + 3; j < profile.length; j++) {
                if (Math.abs(profile[j - 1] - profile[i]) > .05 * contrast) continue;
                split = Math.max(split, Math.min(profile[i] - profile[i - 1], profile[j] - profile[j - 1]));
            }
        }
        double retained = 0;
        for (int x = 48; x < 80; x += 4) {
            retained += new Box(x, 60, 2, 24).mean(image) - new Box(x + 2, 60, 2, 24).mean(image);
        }
        return new Edge(name, indices, contrast, split / contrast, 1 - retained / (8 * contrast));
    }

    static List<Edge> edges() {
        var rows = new ArrayList<Edge>();
        for (int contrast : List.of(80, 220)) {
            rows.add(score("clean", List.of(), contrast, target(0, 0, contrast, false)));
            rows.add(score("doubled", List.of(), contrast, target(0, 0, contrast, true)));
            var aligned = new ArrayList<BufferedImage>();
            int[] shifts = {0, 3, -2};
            int[] radii = {2, 0, 1};
            for (int i = 0; i < shifts.length; i++) {
                var raw = target(shifts[i], radii[i], contrast, false);
                var frame = new BufferedImage(128, 96, BufferedImage.TYPE_INT_RGB);
                for (int y = 0; y < 96; y++) {
                    for (int x = 0; x < 128; x++) {
                        frame.setRGB(x, y, raw.getRGB(Math.clamp(x + shifts[i], 0, 127), y));
                    }
                }
                aligned.add(frame);
            }
            for (var mode : List.of(FocusFusion.PIXEL, FocusFusion.REGIONAL, FocusFusion.ADAPTIVE, FocusFusion.ADAPTIVE_FIXED)) {
                for (var indices : List.of(List.of(0, 1, 2), List.of(0, 2))) {
                    var merger = mode.accumulator(aligned.getFirst());
                    for (int index : indices) merger.add(aligned.get(index));
                    rows.add(score(mode.name(), indices, contrast, merger.image()));
                }
            }
        }
        return rows;
    }
}
