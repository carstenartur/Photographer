package com.photographer.focusstack.analysis.service;

import com.photographer.focusstack.analysis.service.FocusResults.Quality;
import com.photographer.focusstack.analysis.service.FocusResults.Reference;
import com.photographer.focusstack.analysis.service.FocusResults.Stop;
import com.photographer.focusstack.analysis.service.FocusReview.Finding;
import com.photographer.focusstack.analysis.service.FocusReview.Vote;
import com.photographer.focusstack.analysis.service.FocusStudy.Box;
import com.photographer.focusstack.analysis.service.FocusStudy.Capture;
import com.photographer.focusstack.analysis.service.FocusStudy.Detail;
import com.photographer.focusstack.analysis.service.FocusStudy.Frame;
import com.photographer.focusstack.analysis.service.FocusStudy.Series;
import com.photographer.focusstack.analysis.service.FocusStudy.Split;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class FocusPilotTest {
    @TempDir Path dir;

    @Test
    void otherTextureInOneTileStopsTwoFramesEarlyAndLosesAllLineContrast() throws Exception {
        FocusPilotDemo.run(dir);
        var report = FocusPilot.read(dir.resolve("report.json"), FocusResults.Summary.class);
        var result = report.series().getFirst();
        assertEquals(3, result.reference().earliest());
        assertEquals(1, result.advice());
        assertEquals(Stop.EARLY, result.stop());
        assertEquals(0, result.projectedExposuresSaved());
        assertEquals(Quality.PRESERVED, result.fusion().get("full").quality());
        var replay = FocusPilot.read(dir.resolve("replay.json"), FocusPilot.Replay.class);
        var run = replay.runs().get("distractor");
        assertFalse(replay.runs().containsKey("training"));
        assertEquals(3, run.prefixes().size());
        for (int i = 0; i < 3; i++) assertEquals(i + 1, run.prefixes().get(i).coveredTilesPerPrefix().size());
        for (String name : List.of("prefix", "greedy", "selected")) {
            assertEquals(Quality.LOST_OR_ARTIFACT, result.fusion().get(name).quality());
            var workflow = run.workflows().get(name);
            assertEquals(List.of(0), workflow.frames());
            assertEquals(3, workflow.trials().size());
            for (var trial : workflow.trials()) {
                assertTrue(trial.selectionNs() > 0);
                assertEquals(trial.selectionNs() + trial.mergeNs(), trial.totalNs());
            }
        }
        var packet = FocusPilot.read(dir.resolve("comparison-key.json"), FocusReview.Packet.class);
        for (var item : packet.items()) {
            if (item.series().equals("distractor")) {
                assertEquals(item.variant().equals("full") ? 1.0 : 0.0, item.contrast());
                assertNotNull(item.referenceSha256());
            }
        }
        assertEquals(Stop.FALSE_STOP, report.series().getLast().stop());
        assertEquals(Quality.INCONCLUSIVE, report.series().getLast().fusion().get("selected").quality());
        var all = report.groups().get("all");
        assertEquals(2, all.series);
        assertEquals(1, all.incomplete);
        assertEquals(1, all.workflows.get("selected").evaluable);
        assertEquals(2, all.subsetStatus.get("MINIMUM"));

        Files.writeString(dir.resolve("settings.json"), """
                {"blockSize":32,"threshold":0.3,"maxSearchNodes":10000,"repetitions":3,"uploadMiB":50}
                """);
        var pilot = new FocusPilot(dir);
        assertThrows(IllegalArgumentException.class, () -> pilot.phase("replay"));
        assertThrows(IllegalArgumentException.class, () -> pilot.phase("calibrate"));
        Files.writeString(dir.resolve("distractor-0.png"), "changed");
        var changed = new FocusPilot(dir);
        assertThrows(IllegalArgumentException.class, () -> changed.phase("report"));
    }

    @Test
    void boundsDistinguishMissingAdviceDisagreementsAndKnownFailures() {
        var complete = new Reference(2, 2, 0, 3);
        assertEquals(Stop.MISSED, complete.compare(null));
        assertEquals(Stop.ON_TIME, complete.compare(2));
        assertEquals(Stop.LATE, complete.compare(3));
        assertEquals(Stop.CORRECT_ABSTENTION, new Reference(null, null, 0, 3).compare(null));
        var s = series("s", "a", Split.HELD_OUT, "x");
        var sharp = Set.of(Finding.SHARP);
        var blurred = Set.of(Finding.BLURRED);
        var votes = Map.of("s/0/0", new Vote(blurred, sharp), "s/0/1", new Vote(sharp, sharp),
                "s/1/0", new Vote(sharp, sharp), "s/1/1", new Vote(blurred, blurred));
        var ambiguous = FocusResults.reference(s, votes);
        assertEquals(new Reference(2, 1, 1, 4), ambiguous);
        assertEquals(Stop.INDETERMINATE, ambiguous.compare(1));
        assertEquals(Stop.EARLY, new Reference(null, 2, 1, 3).compare(1));
    }

    @Test
    void separatesSafeCaptureFromProcessingAndRejectsAnInadequateFullReference() {
        var series = series("s", "a", Split.HELD_OUT, "x");
        var sharp = new Vote(Set.of(Finding.SHARP), Set.of(Finding.SHARP));
        var sources = Map.of("s/0/0", sharp, "s/0/1", sharp, "s/1/0", sharp, "s/1/1", sharp);
        var ok = new Vote(Set.of(Finding.OK), Set.of(Finding.OK));
        var halo = new Vote(Set.of(Finding.HALO), Set.of(Finding.HALO));
        var reviews = new HashMap<>(Map.of("s/0/full", ok, "s/1/full", ok, "s/0/prefix", halo, "s/1/prefix", ok));
        var coverage = FocusStackCoverage.evaluate(List.of(FocusStackCoverageTest.map(1)), 1, null, 2);
        var full = new FocusReplay.Workflow(List.of(0, 1), List.of(), 10, "full");
        var prefix = new FocusReplay.Workflow(List.of(0), List.of(), 7, "prefix");
        var run = new FocusReplay.Run(List.of(0), List.of(coverage), 1, List.of(), List.of(),
                Map.of("full", full, "prefix", prefix));
        var result = FocusResults.result(series, run, sources, reviews);
        assertEquals(1, result.projectedExposuresSaved());
        assertEquals(3L, result.fusion().get("prefix").observedSavingNs());
        assertEquals(Quality.LOST_OR_ARTIFACT, result.fusion().get("prefix").quality());
        reviews.put("s/0/full", halo);
        var inadequate = FocusResults.result(series, run, sources, reviews);
        assertEquals(Quality.INCONCLUSIVE, inadequate.fusion().get("prefix").quality());
    }

    @Test
    void sortsSelectionsInCaptureOrderAndAbstainsWhenUncovered() {
        var a = FocusStackCoverageTest.map(1, 0, 0, 0, 0, 0);
        var b = FocusStackCoverageTest.map(0, 1, 1, 1, 0, 0);
        var c = FocusStackCoverageTest.map(1, 1, 0, 0, 1, 0);
        var d = FocusStackCoverageTest.map(0, 0, 1, 1, 0, 1);
        var incomplete = FocusStackCoverage.evaluate(List.of(a), 1, null, 1);
        assertEquals(Set.of("full"), FocusReplay.selections(1, null, incomplete).keySet());
        var limited = FocusStackCoverage.evaluate(List.of(a, b, c, d), 1, null, 1);
        assertEquals("SEARCH_LIMIT", limited.subsetStatus());
        var selections = FocusReplay.selections(4, 4, limited);
        assertEquals(List.of(1, 2, 3), selections.get("selected"));
        var reverse = FocusStackCoverage.evaluate(List.of(a, b), 1, List.of(0, 1, 2), 1);
        assertEquals(List.of(1, 0), reverse.greedyFrames());
        assertEquals(List.of(0, 1), FocusReplay.selections(2, 2, reverse).get("greedy"));
    }

    @Test
    void rejectsLeaksAcrossSubjectsIncludingPairsAndRemappedFiles() throws Exception {
        Files.writeString(dir.resolve("one"), "one");
        Files.writeString(dir.resolve("two"), "two");
        var a = series("a", "same", Split.CALIBRATION, "pair");
        var repeat = series("b", "same", Split.HELD_OUT, "other");
        var duplicate = series("c", "different", Split.HELD_OUT, "other");
        var pair = series("d", "another", Split.HELD_OUT, "pair");
        Files.writeString(dir.resolve("other-one"), "JPEG of one");
        Files.writeString(dir.resolve("other-two"), "JPEG of two");
        pair = new Series(pair.id(), pair.subject(), pair.split(), pair.condition(), pair.capture(), pair.crop(),
                List.of(new Frame("other-one", "pair1", "1", 1, 0, 0),
                        new Frame("other-two", "pair2", "2", 1, 0, 0)), pair.details(), false);
        for (Series s : List.of(repeat, duplicate, pair)) {
            var study = new FocusStudy("v1", "test", "lines", null, List.of(a, s));
            assertThrows(IllegalArgumentException.class, () -> study.inspect(dir));
        }
    }

    @Test
    void mapsEveryIntersectedTileAndRejectsOutOfBoundsRegistration() throws Exception {
        assertEquals(List.of(0, 1, 3, 4, 5), series("s", "a", Split.HELD_OUT, "x").tiles(16));
        var image = new BufferedImage(64, 64, BufferedImage.TYPE_INT_RGB);
        image.setRGB(6, 8, 0xffffff);
        Files.write(dir.resolve("one"), FocusReplay.png(image));
        var frame = new Frame("one", "one", "1", 1, 2, 3);
        var crop = frame.registered(dir, new Box(4, 5, 16, 16));
        assertEquals(0xffffff, crop.getRGB(0, 0) & 0xffffff);
        assertThrows(IllegalArgumentException.class, () -> frame.registered(dir, new Box(0, 0, 64, 64)));
    }

    private static Series series(String id, String subject, Split split, String pair) {
        var capture = new Capture("demo", "v1", "file", "50", "2.8", "1/10", 100, "flat", "near-first");
        var frames = List.of(new Frame("one", pair + "1", "1", 1, 0, 0), new Frame("two", pair + "2", "2", 1, 0, 0));
        var details = List.of(new Detail("first", new Box(15, 15, 2, 2), null),
                new Detail("last", new Box(32, 16, 1, 1), null));
        return new Series(id, subject, split, "test", capture, new Box(0, 0, 33, 32), frames, details, false);
    }
}
