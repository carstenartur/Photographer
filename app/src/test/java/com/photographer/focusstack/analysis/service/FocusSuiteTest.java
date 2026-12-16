package com.photographer.focusstack.analysis.service;

import com.photographer.focusstack.analysis.service.FocusStudy.Box;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class FocusSuiteTest {
    @TempDir Path dir;

    @Test
    void checksEveryHttpPrefixAndBlindsFullAndShorterFusionsWithoutInventingLabels() throws Exception {
        var scene = scene(true);
        var file = dir.resolve("suite.json");
        FocusPilot.write(file, List.of(scene));
        var out = FocusSuite.run(file);
        var run = out.resolve("lines");
        var report = FocusPilot.read(run.resolve("report.json"), FocusBenchmark.Report.class);
        var scores = FocusPilot.read(run.resolve("regions.json"), FocusRegionScores.Report.class);
        assertEquals(9, scores.renders().size());
        assertEquals(scene.plan().frames().getFirst().sha256(), scores.inputSha256().getFirst());
        assertEquals(3, scores.renders().stream().filter(FocusRegionScores.Render::fallback).count());
        for (var render : scores.renders()) {
            assertEquals(1, render.regions().size());
            assertEquals(render.mode().equals("ADAPTIVE"), render.regions().getFirst().guardedChanges() != null);
            if (render.fallback()) assertEquals(List.of(0, 1, 2, 3), render.indices());
        }
        var bracket = report.methods().get("SML_BRACKET");
        assertEquals(FocusResults.Stop.NOT_APPLICABLE, bracket.assessment().stop());
        assertNull(bracket.assessment().projectedExposuresSaved());
        assertEquals(List.of(0, 1), bracket.decision().selected());
        for (String mode : List.of("REGIONAL", "ADAPTIVE")) {
            assertEquals(4, report.fusions().get(mode + "-full").frames().size());
            assertEquals(List.of(0, 1), report.fusions().get(mode + "-SML_BRACKET").frames());
        }
        var times = Files.readAllLines(out.resolve("timings.csv"));
        assertEquals(7, times.size());
        assertTrue(times.stream().anyMatch(row -> row.startsWith("lines,ADAPTIVE,SML,4,0,") && row.endsWith(",,")));
        assertTrue(times.stream().anyMatch(row -> row.startsWith("lines,REGIONAL,SML_BRACKET,4,2,")));
        var prefixes = FocusPilot.read(run.resolve("prefixes.json"), FocusStackCoverage.Report[].class);
        assertEquals(4, prefixes.length);
        for (int i = 0; i < 4; i++) assertEquals(i + 1, prefixes[i].coveredTilesPerPrefix().size());
        var source = FocusPilot.read(out.resolve("source-key.json"), FocusReview.Packet.class);
        assertEquals(4, source.items().size());
        var comparison = FocusPilot.read(out.resolve("comparison-key.json"), FocusReview.Packet.class);
        assertEquals(report.fusions().size(), comparison.items().size());
        assertTrue(comparison.items().stream().allMatch(item -> item.referenceSha256() == null));
        assertEquals(report.methods().size() + 1, Files.readAllLines(out.resolve("selections.csv")).size());
        assertThrows(IllegalArgumentException.class, () -> FocusSuite.labels(out));
        rate(out, "source", source, FocusReview.Finding.SHARP);
        var reviewed = FocusPilot.read(FocusSuite.labels(out), FocusSuite.Scene[].class)[0].plan();
        assertEquals(4, reviewed.labels().getFirst().size());
        assertEquals(FocusBenchmarkPlan.Label.SHARP, reviewed.labels().getFirst().getFirst());
        assertThrows(java.nio.file.FileAlreadyExistsException.class, () -> FocusSuite.labels(out));
        rate(out, "comparison", comparison, FocusReview.Finding.OK);
        assertThrows(IllegalArgumentException.class, () -> FocusSuite.review(out));
        rate(out, "comparison", comparison, FocusReview.Finding.INDETERMINATE);
        FocusSuite.review(out);
        assertTrue(Files.exists(out.resolve("review.json")));
    }

    @Test
    void globalThresholdRequiresStrictSeparationAndEvidenceForEveryRegion() {
        var a = new FocusCalibration.Bounds(.1, .5);
        var b = new FocusCalibration.Bounds(.2, .4);
        assertEquals(.4, FocusCalibration.combine(List.of(a, b)).separatingThreshold());
        var tie = new FocusCalibration.Bounds(.4, .8);
        assertNull(FocusCalibration.combine(List.of(b, tie)).separatingThreshold());
        assertNull(FocusCalibration.combine(List.of(a, new FocusCalibration.Bounds(0, 0))).separatingThreshold());
    }

    @Test
    void calibrationUsesOnlyTheOtherSceneAndVerifiesCachedInputs() throws Exception {
        var bars = scene(true);
        var p = bars.plan();
        var labels = List.of(List.of(FocusBenchmarkPlan.Label.SHARP, FocusBenchmarkPlan.Label.BLURRED,
                FocusBenchmarkPlan.Label.BLURRED, FocusBenchmarkPlan.Label.INDETERMINATE));
        var marked = new FocusSuite.Scene("bars", bars.criteria(), new FocusBenchmarkPlan(p.revision(),
                p.frames(), p.crop(), p.regions(), 3, labels, null));
        var other = scene(false);
        var file = dir.resolve("suite.json");
        FocusPilot.write(file, List.of(marked, other));
        var out = FocusSuite.run(file);
        FocusCalibration.run(out);
        var folds = FocusPilot.read(out.resolve("calibration.json"), FocusCalibration.Fold[].class);
        assertNull(folds[0].coverageLimit());
        assertEquals(1, folds[0].reference().earliest());
        assertNull(folds[1].reference().earliestPossible());
        assertEquals(1, folds[0].baseline().regionsWithSharpPass());
        assertNotNull(folds[1].separation());
        assertEquals(0, folds[1].separation().regionsWithSharpPass());
        Files.writeString(out.resolve("bars/frames/000000.png"), "changed");
        assertThrows(IllegalArgumentException.class, () -> FocusCalibration.run(out));
    }

    @Test
    void rejectsReuseAndInvalidIdentifiers() throws Exception {
        var s = scene(false);
        var file = dir.resolve("suite.json");
        FocusPilot.write(file, List.of(s, new FocusSuite.Scene("repeat", s.criteria(), s.plan())));
        assertThrows(IllegalArgumentException.class, () -> FocusSuite.run(file));
        assertThrows(IllegalArgumentException.class, () -> new FocusSuite.Scene("../outside", s.criteria(), s.plan()));
        assertThrows(IllegalArgumentException.class, () -> new FocusSuite.Scene("empty", List.of(), s.plan()));
    }

    @Test
    void flatSeriesSuppliesNoReducedImageEvenWithLabels() throws Exception {
        var file = dir.resolve("suite.json");
        FocusPilot.write(file, List.of(scene(false)));
        var out = FocusSuite.run(file);
        var report = FocusPilot.read(out.resolve("lines/report.json"), FocusBenchmark.Report.class);
        assertTrue(report.methods().get("SML_BRACKET").outputs().isEmpty());
        assertFalse(Files.exists(out.resolve("lines/ADAPTIVE-SML_BRACKET.png")));
        assertTrue(Files.exists(out.resolve("lines/ADAPTIVE-full.png")));
        assertTrue(Files.readAllLines(out.resolve("selections.csv")).stream()
                .anyMatch(row -> row.contains("SML_BRACKET,4,,UNCOVERED,0,,,")));
    }

    private static void rate(Path out, String folder, FocusReview.Packet key, FocusReview.Finding value)
            throws Exception {
        var votes = new TreeMap<String, Set<FocusReview.Finding>>();
        for (var item : key.items()) votes.put(item.token(), Set.of(value));
        for (int i = 1; i <= 2; i++) {
            var file = out.resolve(folder).resolve("reader-" + i + ".json");
            FocusPilot.JSON.writeValue(file.toFile(), new FocusReview.Sheet(votes));
        }
    }

    private FocusSuite.Scene scene(boolean bars) throws Exception {
        var frames = new ArrayList<FocusBenchmarkPlan.Input>();
        var box = new Box(0, 0, 64, 64);
        for (int i = 0; i < 4; i++) {
            var image = new BufferedImage(64, 64, BufferedImage.TYPE_INT_RGB);
            for (int y = 0; y < 64; y++) {
                for (int x = 0; x < 64; x++) {
                    int v = bars && i == 0 ? (x % 2) * 255 : (bars ? 100 : 110) + i;
                    image.setRGB(x, y, v * 0x010101);
                }
            }
            String name = (bars ? "bars" : "flat") + i + ".png";
            Path path = Files.write(dir.resolve(name), FocusReplay.png(image));
            frames.add(new FocusBenchmarkPlan.Input(name, FocusStudy.hash(path), 1, 0, 0));
        }
        var plan = new FocusBenchmarkPlan("fixture", frames, box, List.of(box), 3,
                bars ? null : List.of(Collections.nCopies(4, FocusBenchmarkPlan.Label.BLURRED)), null);
        return new FocusSuite.Scene("lines", List.of("Vertical stripes"), plan);
    }
}
