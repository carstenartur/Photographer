package com.photographer.focusstack.analysis.service;

import com.photographer.focusstack.analysis.service.FocusStudy.Box;
import com.photographer.focusstack.analysis.service.FocusStudy.Frame;
import com.photographer.focusstack.analysis.service.FocusStudy.Target;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Random;

import static com.photographer.focusstack.analysis.service.FocusStudy.require;

/** Local disk experiment. Rows in labels correspond to required details, columns to capture positions. */
record FocusBenchmarkPlan(String revision, List<Input> frames, Box crop, List<Box> regions, int trials,
                          List<List<Label>> labels, List<Target> targets) {
    enum Label { SHARP, BLURRED, INDETERMINATE }
    record Input(String file, String sha256, double scale, double dx, double dy) {
        Frame frame() {
            return new Frame(file, sha256, file, scale, dx, dy);
        }
    }

    FocusBenchmarkPlan {
        require(revision != null && !revision.isBlank() && frames.size() >= 2 && !regions.isEmpty(), "Empty plan");
        require(trials >= 3 && trials % 2 == 1, "Use an odd count of at least three trials");
        require((long) Math.ceilDiv(crop.width(), 16) * Math.ceilDiv(crop.height(), 16)
                <= FocusStackCoverage.MAX_TILES, "Reduce crop size");
        var first = frames.getFirst();
        require(first.scale == 1 && first.dx == 0 && first.dy == 0, "Anchor the crop at frame zero");
        var hashes = new HashSet<String>();
        for (var input : frames) {
            require(input.sha256.matches("[0-9a-f]{64}") && hashes.add(input.sha256), "Invalid or duplicate digest");
            require(input.frame().raw() == first.frame().raw(), "Mixed sources");
        }
        for (var box : regions) {
            box.inside(crop.width(), crop.height());
            require(box.width() >= 8 && box.height() >= 8, "At least 8x8 per region");
        }
        if (labels != null) {
            require(labels.size() == regions.size(), "Missing labels");
            for (var row : labels) {
                require(row.size() == frames.size() && row.stream().noneMatch(java.util.Objects::isNull),
                        "One independent rating per frame and region required");
            }
        }
        if (targets != null) {
            require(targets.size() == regions.size(), "Missing contrast targets");
            for (int i = 0; i < targets.size(); i++) {
                new FocusStudy.Detail("contrast", regions.get(i), targets.get(i));
            }
        }
    }

    static Path image(Path dir, int index) {
        return dir.resolve(String.format(Locale.ROOT, "%06d.png", index));
    }

    /** Decode once. All methods read the same 8-bit crops, without keeping the stack in memory. */
    List<String> develop(Path input, Path output) throws Exception {
        var hashes = new ArrayList<String>();
        for (var entry : frames) {
            require(FocusStudy.hash(input.resolve(entry.file)).equals(entry.sha256), "Changed file: " + entry.file);
            var cropImage = entry.frame().registered(input, crop);
            Path file = image(output, hashes.size());
            Files.write(file, FocusReplay.png(cropImage));
            hashes.add(FocusStudy.hash(file));
            if (hashes.size() % 50 == 0) System.out.println("Developed " + hashes.size() + "/" + frames.size());
        }
        return hashes;
    }

    /** The line amplitudes, not a sharpness operator, determine the known labels. */
    static FocusBenchmarkPlan synthetic(Path dir, boolean complete) throws Exception {
        Files.createDirectories(dir);
        var boxes = List.of(new Box(40, 16, 16, 32), new Box(104, 16, 16, 32), new Box(168, 16, 16, 32));
        var entries = new ArrayList<Input>();
        var labels = new ArrayList<List<Label>>();
        for (int d = 0; d < boxes.size(); d++) labels.add(new ArrayList<>());
        var random = new Random(493);
        for (int i = 0; i < 65; i++) {
            var image = new BufferedImage(192, 64, BufferedImage.TYPE_INT_RGB);
            for (int d = 0; d < boxes.size(); d++) {
                int distance = Math.abs(i - (10 + 22 * d));
                int amplitude = !complete && d == 2 ? 0 : Math.max(0, 120 - 24 * distance);
                labels.get(d).add(amplitude >= 96 ? Label.SHARP : Label.BLURRED);
                for (int y = 0; y < 64; y++) {
                    for (int x = 0; x < 64; x++) {
                        int v = 128 + random.nextInt(-2, 3);
                        if (i == 0 && x < 32) v = (x + y) % 2 * 255;
                        if (x >= 40 && x < 56 && y >= 16 && y < 48) {
                            v += ((x - 40) / (d + 1)) % 2 == 0 ? amplitude : -amplitude;
                        }
                        image.setRGB(d * 64 + x, y, v * 0x010101);
                    }
                }
            }
            Path file = Files.write(image(dir, i), FocusReplay.png(image));
            entries.add(new Input(file.getFileName().toString(), FocusStudy.hash(file), 1, 0, 0));
        }
        var targets = new ArrayList<Target>();
        for (int d = 0; d < boxes.size(); d++) {
            targets.add(new Target(new Box(0, 2, 1, 28), new Box(d + 1, 2, 1, 28)));
        }
        return new FocusBenchmarkPlan("lines-v1", entries, new Box(0, 0, 192, 64), boxes, 3, labels, targets);
    }
}
