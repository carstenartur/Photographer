package com.photographer.focusstack.analysis.service;

import com.photographer.focusstack.analysis.service.FocusReview.Finding;
import com.photographer.focusstack.analysis.service.FocusReview.Packet;
import com.photographer.focusstack.analysis.service.FocusReview.Sheet;
import com.photographer.focusstack.analysis.service.FocusStudy.Box;
import com.photographer.focusstack.analysis.service.FocusStudy.Capture;
import com.photographer.focusstack.analysis.service.FocusStudy.Detail;
import com.photographer.focusstack.analysis.service.FocusStudy.Frame;
import com.photographer.focusstack.analysis.service.FocusStudy.Series;
import com.photographer.focusstack.analysis.service.FocusStudy.Split;
import com.photographer.focusstack.analysis.service.FocusStudy.Target;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;

/** Known line pairs and a distracting texture in the same tile. No camera or human judgments simulated as data. */
final class FocusPilotDemo {
    /** Decoder and fusion check only. These repository samples have no verified focus order. */
    static void rawSmoke(Path dir) throws Exception {
        Path samples = Path.of("../canon-cr3-imageio/src/test/resources/samples");
        var frames = List.of(new Frame("sample.cr3", "a", "unknown", 1, 0, 0),
                new Frame("sample-tele.cr3", "b", "unknown", 1, 0, 0),
                new Frame("sample-wide.cr3", "c", "unknown", 1, 0, 0));
        var capture = new Capture("Canon PowerShot G5 X Mark II", "unknown", "file", "8.8 mm",
                "2.8", "0.3 s", 125, "unknown", "fixture order");
        var detail = new Detail("Technical check only", new Box(50, 50, 128, 128), null);
        var series = new Series("smoke", "fixtures", Split.CALIBRATION, "smoke", capture,
                new Box(2400, 1600, 512, 512), frames, List.of(detail), true);
        var settings = new FocusStudy.Settings(64, 0.3, 10_000, 3, 50);
        var study = new FocusStudy("raw-smoke-v1", "local", "No optical labels", "EDF variance 5", List.of(series));
        FocusPilot.write(dir.resolve("inputs.json"), study.inspect(samples));
        FocusPilot.write(dir.resolve("settings.json"), settings);
        FocusPilot.write(dir.resolve("smoke.json"), new FocusReplay(samples, settings).run(series, dir));
    }

    static void run(Path dir) throws Exception {
        var study = new FocusStudy("synthetic-v1", "demo", "Resolve alternating bright and dark columns", null,
                List.of(series(dir, "training", Split.CALIBRATION, 1, false),
                        series(dir, "distractor", Split.HELD_OUT, 2, true),
                        series(dir, "incomplete", Split.HELD_OUT, -1, true)));
        FocusPilot.write(dir.resolve("study.json"), study);
        FocusPilot.write(dir.resolve("settings.json"), new FocusStudy.Settings(64, 0.3, 10_000, 3, 50));
        var pilot = new FocusPilot(dir);
        pilot.phase("prepare");
        label(dir, "source");
        pilot.phase("calibrate");
        pilot.phase("freeze");
        pilot.phase("replay");
        pilot.phase("blind");
        label(dir, "comparison");
        pilot.phase("report");
    }

    private static Series series(Path dir, String id, Split split, int sharp, boolean texture) throws Exception {
        var frames = new ArrayList<Frame>();
        for (int i = 0; i < 3; i++) {
            var image = new BufferedImage(64, 64, BufferedImage.TYPE_INT_RGB);
            for (int y = 0; y < 64; y++) {
                for (int x = 0; x < 64; x++) {
                    int grey = 120;
                    if (texture && i == 0 && x < 32) grey = (x + y) % 2 * 255;
                    if (i == sharp && x >= 40 && x < 56 && y >= 16 && y < 48) grey = x % 2 * 255;
                    image.setRGB(x, y, grey * 0x010101);
                }
            }
            // Distinguish files without changing the target or passing a tile on the marker alone.
            image.setRGB(63, 63, 0x808080 + 3 * (sharp + 1) + i);
            String name = id + "-" + i + ".png";
            Files.write(dir.resolve(name), FocusReplay.png(image));
            frames.add(new Frame(name, id + "-" + i, Integer.toString(i), 1, 0, 0));
        }
        var capture = new Capture("synthetic", "v1", "none", "n/a", "n/a", "n/a", 100, "flat", "ascending");
        var target = new Target(new Box(3, 2, 1, 28), new Box(4, 2, 1, 28));
        var detail = new Detail("Resolve eight line pairs", new Box(40, 16, 16, 32), target);
        return new Series(id, id, split, "synthetic", capture, new Box(0, 0, 64, 64), frames, List.of(detail), false);
    }

    private static void label(Path dir, String name) throws Exception {
        var packet = FocusPilot.read(dir.resolve(name + "-key.json"), Packet.class);
        var ratings = new TreeMap<String, Set<Finding>>();
        for (var item : packet.items()) {
            boolean lines = item.contrast() != null && item.contrast() > 0.9;
            Finding finding = name.equals("source") ? (lines ? Finding.SHARP : Finding.BLURRED)
                    : (lines ? Finding.OK : Finding.LOST_LINE);
            ratings.put(item.token(), Set.of(finding));
        }
        for (int i = 1; i <= 2; i++) {
            FocusPilot.JSON.writeValue(dir.resolve(name + "/reader-" + i + ".json").toFile(), new Sheet(ratings));
        }
    }
}
