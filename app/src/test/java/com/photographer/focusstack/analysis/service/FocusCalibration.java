package com.photographer.focusstack.analysis.service;

import com.photographer.focusstack.analysis.service.FocusBenchmarkPlan.Label;
import com.photographer.focusstack.analysis.service.FocusStackCoverage.FrameMap;
import com.photographer.focusstack.analysis.service.FocusSuite.Scene;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static com.photographer.focusstack.analysis.service.FocusStudy.require;

/** Can one global tile threshold retain a known sharp source for each detail and reject other frames? */
final class FocusCalibration {
    record Bounds(double maxRejected, double minBestSharp) {
        Double separatingThreshold() {
            // Pass is inclusive. A tie with a rejected frame cannot separate the two.
            return minBestSharp > maxRejected ? minBestSharp : null;
        }
    }

    record Check(double threshold, Integer firstCovered, int falsePasses, int uncertainPasses,
                 int regionsWithSharpPass, int regions) {}
    record Fold(String heldOut, Bounds training, FocusResults.Reference reference,
                Check baseline, Check coverageLimit, Check separation) {}
    private record Sample(Scene scene, List<FrameMap> maps, List<Integer> tiles, Bounds bounds) {}

    static void run(Path root) throws Exception {
        Path suite = root.resolve("suite.json");
        var scenes = FocusSuite.readScenes(suite);
        require(scenes.length > 1, "Need multiple scenes for cross-validation");
        var samples = new ArrayList<Sample>();
        var processor = new ImageJProcessor();
        for (var scene : scenes) {
            var plan = scene.plan();
            require(plan.labels() != null, "Supply source judgments before calibration");
            Path dir = root.resolve(scene.id());
            var report = FocusPilot.read(dir.resolve("report.json"), FocusBenchmark.Report.class);
            require(plan.equals(FocusPilot.read(dir.resolve("plan.json"), FocusBenchmarkPlan.class))
                    && report.planSha256().equals(FocusStudy.hash(dir.resolve("plan.json"))), "Scene changed");
            for (var box : plan.regions()) {
                require(box.x() % 64 == 0 && box.y() % 64 == 0 && box.width() == 64 && box.height() == 64,
                        "Each calibration region must match one 64-pixel tile");
            }
            int columns = Math.ceilDiv(plan.crop().width(), 64);
            var tiles = plan.regions().stream().map(b -> b.y() / 64 * columns + b.x() / 64).toList();
            var maps = new ArrayList<FrameMap>();
            for (int i = 0; i < plan.frames().size(); i++) {
                Path png = FocusBenchmarkPlan.image(dir.resolve("frames"), i);
                require(FocusStudy.hash(png).equals(report.cropSha256().get(i)), "Changed calibration crop");
                maps.add(processor.coverageMap(Files.readAllBytes(png), 64));
            }
            double rejected = 0, limit = 1;
            for (int d = 0; d < tiles.size(); d++) {
                double best = 0;
                for (int i = 0; i < maps.size(); i++) {
                    double score = score(maps.get(i), tiles.get(d));
                    if (plan.labels().get(d).get(i) == Label.SHARP) best = Math.max(best, score);
                    else rejected = Math.max(rejected, score);
                }
                limit = Math.min(limit, best);
            }
            samples.add(new Sample(scene, maps, tiles, new Bounds(rejected, limit)));
        }
        var folds = new ArrayList<Fold>();
        for (var test : samples) {
            var train = samples.stream().filter(s -> s != test).map(Sample::bounds).toList();
            var bounds = combine(train);
            var coverage = bounds.minBestSharp > 0 ? check(test, bounds.minBestSharp) : null;
            var reference = FocusDecisions.reference(test.scene.plan().labels(), FocusDecisions.all(test.maps.size()));
            folds.add(new Fold(test.scene.id(), bounds, reference, check(test, FocusScan.THRESHOLD), coverage,
                    bounds.separatingThreshold() == null ? null : coverage));
        }
        FocusPilot.write(root.resolve("calibration.json"), folds);
    }

    static Bounds combine(List<Bounds> train) {
        return new Bounds(train.stream().mapToDouble(Bounds::maxRejected).max().orElseThrow(),
                train.stream().mapToDouble(Bounds::minBestSharp).min().orElseThrow());
    }

    private static double score(FrameMap frame, int tile) {
        int width = frame.map().width();
        return frame.map().scores()[tile / width][tile % width];
    }

    private static Check check(Sample test, double threshold) {
        int rejected = 0, uncertain = 0, covered = 0;
        for (int d = 0; d < test.tiles.size(); d++) {
            boolean sharp = false;
            for (int i = 0; i < test.maps.size(); i++) {
                if (score(test.maps.get(i), test.tiles.get(d)) < threshold) continue;
                switch (test.scene.plan().labels().get(d).get(i)) {
                    case SHARP -> sharp = true;
                    case BLURRED -> rejected++;
                    case INDETERMINATE -> uncertain++;
                }
            }
            if (sharp) covered++;
        }
        var result = FocusStackCoverage.evaluate(test.maps, threshold, test.tiles, 10_000);
        return new Check(threshold, result.firstCoveredPrefixLength(), rejected, uncertain, covered, test.tiles.size());
    }
}
