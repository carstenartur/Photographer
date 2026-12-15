package com.photographer.focusstack.analysis.service;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.photographer.focusstack.analysis.service.FocusReview.Packet;
import com.photographer.focusstack.analysis.service.FocusReview.Vote;
import com.photographer.focusstack.analysis.service.FocusStudy.Settings;
import com.photographer.focusstack.analysis.service.FocusStudy.Split;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Map;
import java.util.TreeMap;

import static com.photographer.focusstack.analysis.service.FocusStudy.hash;
import static com.photographer.focusstack.analysis.service.FocusStudy.require;

/** Local, test-scope entry point for the optical pilot. Each phase consumes the previous phase's evidence. */
public final class FocusPilot {
    static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .enable(DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS);

    record Manifest(FocusStudy.Inputs inputs, Settings settings, String sourceKeySha256, Map<String, Vote> labels) {}
    record Replay(String manifestSha256, Map<String, FocusReplay.Run> runs) {}

    private final Path dir;
    private final FocusStudy study;
    private final FocusStudy.Inputs inputs;
    private final Path sourceKey;
    private final Path manifest;
    private final Path replay;

    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[1]).toAbsolutePath();
        if (args[0].equals("demo")) {
            dir = Files.createTempDirectory(Files.createDirectories(dir), "synthetic-");
            FocusPilotDemo.run(dir);
        } else if (args[0].equals("benchmark")) {
            dir = FocusBenchmark.run(dir);
        } else if (args[0].equals("benchmark-suite")) {
            dir = FocusSuite.run(dir);
        } else if (args[0].equals("suite-calibration")) {
            FocusCalibration.run(dir);
        } else if (args[0].equals("suite-labels")) {
            dir = FocusSuite.labels(dir);
        } else if (args[0].equals("suite-review")) {
            FocusSuite.review(dir);
        } else if (args[0].equals("benchmark-raw")) {
            dir = FocusBenchmark.fullRaw(dir);
        } else if (args[0].equals("benchmark-demo")) {
            dir = FocusBenchmark.demo(dir);
        } else if (args[0].equals("raw-smoke")) {
            dir = Files.createTempDirectory(Files.createDirectories(dir), "raw-smoke-");
            FocusPilotDemo.rawSmoke(dir);
        } else {
            new FocusPilot(dir).phase(args[0]);
        }
        System.out.println("Focus pilot " + args[0] + " completed in " + dir);
    }

    FocusPilot(Path dir) throws Exception {
        this.dir = dir;
        study = read(dir.resolve("study.json"), FocusStudy.class);
        inputs = study.inspect(dir);
        sourceKey = dir.resolve("source-key.json");
        manifest = dir.resolve("manifest.json");
        replay = dir.resolve("replay.json");
    }

    void phase(String phase) throws Exception {
        Path inventory = dir.resolve("inputs.json");
        if (phase.equals("prepare")) {
            var packet = new FocusReview(dir.resolve("source"));
            for (var s : study.series()) {
                for (int i = 0; i < s.frames().size(); i++) {
                    var image = s.frames().get(i).registered(dir, s.crop());
                    for (int d = 0; d < s.details().size(); d++) packet.add(s, d, Integer.toString(i), image, null);
                }
            }
            write(inventory, inputs);
            write(sourceKey, packet.finish(hash(inventory)));
            return;
        }
        Packet sources = read(sourceKey, Packet.class);
        require(inputs.equals(read(inventory, FocusStudy.Inputs.class)) && sources.parentSha256().equals(hash(inventory)),
                "Plan, machine, versions or inputs changed after preparation");
        var settings = read(dir.resolve("settings.json"), Settings.class);
        var labels = FocusReview.read(dir.resolve("source"), sources, true);
        var current = new Manifest(inputs, settings, hash(sourceKey), labels);
        Path calibration = dir.resolve("calibration.json");
        if (phase.equals("calibrate")) {
            require(!Files.exists(manifest), "Protocol already frozen");
            var runs = measure(Split.CALIBRATION, settings);
            var results = FocusResults.summarize(study, Split.CALIBRATION, runs, labels, null);
            JSON.writerWithDefaultPrettyPrinter().writeValue(calibration.toFile(),
                    new Calibration(settings, runs, results));
            return;
        }
        if (phase.equals("freeze")) {
            require(study.series().stream().anyMatch(s -> s.split() == Split.HELD_OUT), "No held-out subjects");
            require(read(calibration, Calibration.class).settings.equals(settings), "Calibrate final settings first");
            for (var s : study.series()) s.tiles(settings.blockSize());
            write(manifest, current);
            return;
        }
        require(current.equals(read(manifest, Manifest.class)), "Frozen protocol or source ratings changed");
        if (phase.equals("replay")) {
            Files.createDirectory(dir.resolve("results"));
            write(replay, new Replay(hash(manifest), measure(Split.HELD_OUT, settings)));
            return;
        }
        var measured = read(replay, Replay.class);
        require(measured.manifestSha256.equals(hash(manifest)), "Manifest changed");
        Path comparisonKey = dir.resolve("comparison-key.json");
        if (phase.equals("blind")) {
            write(comparisonKey, FocusReview.comparisons(dir, study, sources, labels, measured.runs, hash(replay)));
        } else if (phase.equals("report")) {
            var packet = read(comparisonKey, Packet.class);
            require(packet.parentSha256().equals(hash(replay)), "Replay changed");
            var votes = FocusReview.read(dir.resolve("comparison"), packet, false);
            var summary = FocusResults.summarize(study, Split.HELD_OUT, measured.runs, labels, votes);
            write(dir.resolve("report.json"), summary);
        } else {
            throw new IllegalArgumentException("Unknown phase " + phase);
        }
    }

    private record Calibration(Settings settings, Map<String, FocusReplay.Run> runs, FocusResults.Summary summary) {}

    private Map<String, FocusReplay.Run> measure(Split split, Settings settings) throws Exception {
        var runner = new FocusReplay(dir, settings);
        var runs = new TreeMap<String, FocusReplay.Run>();
        for (var s : study.series()) {
            if (s.split() != split) continue;
            Path folder = split == Split.CALIBRATION ? null : Files.createDirectory(dir.resolve("results").resolve(s.id()));
            runs.put(s.id(), runner.run(s, folder));
        }
        require(!runs.isEmpty(), "Missing series for " + split);
        return runs;
    }

    static <T> T read(Path file, Class<T> type) throws Exception {
        return JSON.readValue(file.toFile(), type);
    }

    static void write(Path file, Object value) throws Exception {
        byte[] bytes = JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(value);
        Files.write(file, bytes, StandardOpenOption.CREATE_NEW);
    }
}
