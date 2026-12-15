package com.photographer.focusstack.analysis.service;

import com.photographer.focusstack.analysis.service.FocusBenchmarkPlan.Label;
import com.photographer.focusstack.analysis.service.FocusDecisions.Sampling;
import com.photographer.focusstack.analysis.service.FocusResults.Stop;
import com.photographer.focusstack.analysis.service.FocusStudy.Box;
import com.photographer.focusstack.cr3.testutil.Cr3TestData;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class FocusBenchmarkTest {
    @TempDir Path dir;

    @Test
    void fullRawReplayChecksOriginalsAndKeepsTheWarmupOutOfTheMedian() throws Exception {
        Path raw = Path.of("../canon-cr3-imageio/src/test/resources/com/photographer/focusstack/cr3/imageio/four-sites.cr3");
        Path first = Files.copy(raw, dir.resolve("first.cr3"));
        Path second = Files.write(dir.resolve("second.cr3"), Cr3TestData.concat(
                Files.readAllBytes(first), Cr3TestData.buildBox("free", new byte[8])));
        var inputs = List.of(new FocusBenchmarkPlan.Input("first.cr3", FocusStudy.hash(first), 1, 0, 0),
                new FocusBenchmarkPlan.Input("second.cr3", FocusStudy.hash(second), 1, 0, 0));
        var box = new Box(0, 0, 8, 8);
        Path plan = dir.resolve("plan.json");
        FocusPilot.write(plan, new FocusBenchmarkPlan("raw", inputs, box, List.of(box), 3, null, null));
        var output = FocusBenchmark.fullRaw(plan);
        var report = FocusPilot.read(output.resolve("report.json"), FocusBenchmark.RawReport.class);
        assertEquals(2, report.frames());
        assertEquals(3, report.trialsNs().size());
        assertNotNull(report.warmupCost());
        assertEquals(3, report.trialCosts().size());
        assertEquals(FocusGradients.INSTANCE.blend() != null, report.vectorBlend());
        for (var cost : report.trialCosts()) {
            assertTrue(cost.cpuNs() == null || cost.cpuNs() >= 0);
            assertTrue(cost.allocatedBytes() == null || cost.allocatedBytes() >= 0);
        }
        assertEquals(report.trialsNs().stream().sorted().toList().get(1), report.medianNs());
        assertEquals(FocusStudy.hash(plan), report.planSha256());
        assertTrue(report.pngSha256().matches("[0-9a-f]{64}"));
        Files.write(second, Files.readAllBytes(first));
        assertThrows(IllegalArgumentException.class, () -> FocusBenchmark.fullRaw(plan));
    }

    @Test
    void longStackSeparatesStopFromSubsetAndCountsNoFalseSavings() throws Exception {
        for (boolean complete : new boolean[]{true, false}) {
            Path input = dir.resolve(Boolean.toString(complete));
            var plan = FocusBenchmarkPlan.synthetic(input, complete);
            Path file = input.resolve("plan.json");
            FocusPilot.write(file, plan);
            Path run = FocusBenchmark.run(file);
            var report = FocusPilot.read(run.resolve("report.json"), FocusBenchmark.Report.class);
            var csv = Files.readAllLines(run.resolve("summary.csv"));
            assertEquals(report.methods().size() + 1, csv.size());
            assertTrue(csv.stream().allMatch(line -> line.split(",", -1).length == 15));
            assertEquals(65, report.cropSha256().size());
            assertEquals(65, report.fusions().get("full").frames().size());
            assertEquals(3, report.fusions().get("pyramid").trialsNs().size());
            var tile = report.methods().get("TILE_64");
            assertEquals(1, tile.decision().advice());
            assertEquals(complete ? Stop.EARLY : Stop.FALSE_STOP, tile.assessment().stop());
            assertEquals(0, tile.assessment().projectedExposuresSaved());
            var bracket = report.methods().get("SML_BRACKET");
            assertNull(bracket.decision().advice());
            assertEquals(complete ? 9 : 0, bracket.decision().selected().size());
            if (complete) assertTrue(report.fusions().get(bracket.outputs().get("selected")).missingDetails().isEmpty());
            var sml = report.methods().get("SML");
            if (complete) {
                assertEquals(54, sml.assessment().reference().earliest());
                assertEquals(57, sml.decision().advice());
                assertEquals(8, sml.assessment().projectedExposuresSaved());
                assertEquals(List.of(10, 32, 54), sml.decision().selected());
                var selected = report.fusions().get(sml.outputs().get("selected"));
                assertTrue(selected.missingDetails().isEmpty());
                assertTrue(selected.signedContrast().stream().allMatch(c -> c > .9));
                assertEquals(Stop.MISSED, report.methods().get("TENENGRAD").assessment().stop());
                var smaller = report.methods().get("TILE_32");
                assertEquals(Stop.ON_TIME, smaller.assessment().stop());
                assertEquals(List.of(0, 1), report.fusions().get(smaller.outputs().get("selected")).missingDetails());
            } else {
                assertNull(sml.decision().advice());
                assertEquals(Stop.CORRECT_ABSTENTION, sml.assessment().stop());
                assertEquals("UNCOVERED", sml.decision().status());
                assertTrue(sml.outputs().isEmpty());
            }
        }
    }

    @Test
    void bracketKeepsEndpointPeaksAndNeighboursWithoutIssuingAdvice() {
        var result = FocusDecisions.bracket(new double[][]{{9, 1}, {5, 1}, {2, 1}, {1, 2}, {1, 8}});
        assertNull(result.advice());
        assertEquals(List.of(0, 4), result.peaks());
        assertEquals(List.of(0, 1, 3, 4), result.selected());
        assertEquals("BRACKETED", result.status());
        assertTrue(result.greedy().isEmpty());
        var ties = FocusDecisions.bracket(new double[][]{{1, 1}, {4, 1}, {4, 8}, {1, 2}});
        assertEquals(List.of(0, 1, 2, 3), ties.selected());
        var flat = FocusDecisions.bracket(new double[][]{{1, 5}, {8, 5.1}, {3, 5}});
        assertEquals("UNCOVERED", flat.status());
        assertTrue(flat.selected().isEmpty());
    }

    @Test
    void ignoresFuturePeaksWhenGivingAdviceAndNeverConsultsSkippedPositions() {
        double[][] scores = {{1}, {2}, {5}, {4}, {3}, {20}, {12}, {9}};
        var result = FocusDecisions.curves(scores, Sampling.EVERY);
        assertEquals(5, result.advice());
        assertEquals(List.of(5), result.selected());
        var truncated = FocusDecisions.curves(Arrays.copyOf(scores, 5), Sampling.EVERY);
        assertEquals(truncated.prefix(), result.prefix());
        assertNull(FocusDecisions.curves(Arrays.copyOf(scores, 4), Sampling.EVERY).advice());
        for (Sampling sampling : List.of(Sampling.ADAPTIVE, Sampling.STRIDE_FOUR)) {
            var sampled = FocusDecisions.curves(scores, sampling);
            var changed = Arrays.stream(scores).map(double[]::clone).toArray(double[][]::new);
            for (int i = 0; i < scores.length; i++) {
                if (!sampled.observed().contains(i)) changed[i][0] = 1000;
            }
            assertEquals(sampled, FocusDecisions.curves(changed, sampling));
        }
    }

    @Test
    void noLabelsOrUncertainFramesNeverBecomeOpticalEvidence() throws Exception {
        var p = FocusBenchmarkPlan.synthetic(dir, true);
        var unknown = new FocusBenchmarkPlan(p.revision(), p.frames(), p.crop(), p.regions(), 3, null, null);
        var decision = FocusDecisions.curves(new double[][]{{1}, {4}, {1}, {1}}, Sampling.EVERY);
        assertNull(FocusDecisions.assess(unknown, decision).projectedExposuresSaved());
        assertEquals(Stop.INDETERMINATE, FocusDecisions.assess(unknown, decision).stop());
        var labels = List.of(List.of(Label.BLURRED, Label.INDETERMINATE, Label.SHARP));
        assertEquals(Stop.INDETERMINATE, FocusDecisions.reference(labels, List.of(0, 1, 2)).compare(2));
        assertThrows(IllegalArgumentException.class, () -> new FocusBenchmarkPlan(p.revision(), p.frames(),
                p.crop(), p.regions(), 3, labels, null));
        Files.writeString(dir.resolve(p.frames().getFirst().file()), "broken");
        assertThrows(IllegalArgumentException.class, () -> p.develop(dir, dir.resolve("unused")));
    }

    @Test
    void exactDetailMeasurementsRejectFlatRegionsAndAdaptToLocalTexture() {
        var b = new Box(0, 0, 65, 47);
        var image = new BufferedImage(65, 47, BufferedImage.TYPE_INT_RGB);
        for (var method : FocusMeasures.values()) assertEquals(0, method.score(FocusMeasures.luma(image, b)));
        for (int x = 0; x < 30; x += 2) {
            for (int y = 0; y < 22; y++) image.setRGB(x, y, 0xffffff);
        }
        var luma = FocusMeasures.luma(image, b);
        assertTrue(FocusMeasures.ADAPTIVE_SML.score(luma) > FocusMeasures.SML.score(luma));
        assertTrue(FocusMeasures.HAAR.score(luma) > 0);
    }

    @Test
    void pyramidReconstructsConstantSequenceIncludingOddEdgesInColour() {
        var image = new BufferedImage(53, 47, BufferedImage.TYPE_INT_RGB);
        var random = new Random(493);
        var pyramid = new FocusPyramid(53, 47);
        for (int y = 0; y < 47; y++) {
            for (int x = 0; x < 53; x++) image.setRGB(x, y, random.nextInt());
        }
        for (int i = 0; i < 3; i++) pyramid.add(image);
        assertArrayEquals(image.getRGB(0, 0, 53, 47, null, 0, 53),
                pyramid.image().getRGB(0, 0, 53, 47, null, 0, 53));
    }

    @Test
    void tileResultIsIdenticalToTheBoundedAlgorithmOnTheSameInputs() throws Exception {
        var plan = FocusBenchmarkPlan.synthetic(dir, true);
        var small = new FocusBenchmarkPlan(plan.revision(), plan.frames().subList(1, 40), plan.crop(),
                plan.regions().subList(0, 2), 3, null, null);
        var images = Files.createDirectory(dir.resolve("crops"));
        small.develop(dir, images);
        var result = new FocusScan().measure(small, images).decisions().get("TILE_32");
        var processor = new ImageJProcessor();
        var maps = new ArrayList<FocusStackCoverage.FrameMap>();
        for (int i = 0; i < small.frames().size(); i++) {
            maps.add(processor.coverageMap(Files.readAllBytes(FocusBenchmarkPlan.image(images, i)), 32));
        }
        var reference = FocusStackCoverage.evaluate(maps, .3, List.of(1, 3, 7, 9), 10_000);
        assertEquals(reference.firstCoveredPrefixLength(), result.advice());
        assertEquals(reference.subsetStatus(), result.status());
        assertEquals(reference.selectedFrames().stream().sorted().toList(), result.selected());
        while (maps.size() < 49) maps.add(maps.getLast());
        assertThrows(IllegalArgumentException.class, () -> FocusStackCoverage.evaluate(maps, .3, null, 10_000));
    }
}
