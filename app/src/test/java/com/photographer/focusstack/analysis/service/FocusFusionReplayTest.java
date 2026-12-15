package com.photographer.focusstack.analysis.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import tools.jackson.databind.json.JsonMapper;

import javax.imageio.ImageIO;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Opt-in replay of prepared crops. Keeps RAW preparation and input verification outside the timings. */
@EnabledIfSystemProperty(named = "focus.fusion.replay", matches = ".+")
class FocusFusionReplayTest {
    @Test
    void compareOnVerifiedCrops() throws Exception {
        Path input = Path.of(System.getProperty("focus.fusion.replay"));
        var report = JsonMapper.builder().build().readTree(input.resolve("report.json").toFile());
        var hashes = report.required("cropSha256");
        assertTrue(hashes.isArray() && hashes.size() > 0);
        var frames = new ArrayList<Path>();
        for (int i = 0; i < hashes.size(); i++) {
            var frame = input.resolve("frames").resolve(String.format(Locale.ROOT, "%06d.png", i));
            assertEquals(hashes.get(i).asString(), sha256(frame), frame.toString());
            frames.add(frame);
        }

        Path output = Files.createTempDirectory(Files.createDirectories(Path.of("target")), "fusion-");
        var outputs = new EnumMap<FocusFusion, String>(FocusFusion.class);
        var order = List.of(FocusFusion.PIXEL, FocusFusion.REGIONAL);
        var results = new StringBuilder("trial,method,nanoseconds,sha256\n");
        for (int trial = 0; trial <= 3; trial++) {
            for (var method : trial % 2 == 0 ? order : order.reversed()) {
                Path png = output.resolve(method.name() + ".png");
                long start = System.nanoTime();
                merge(method, frames, png);
                long elapsed = System.nanoTime() - start;
                String digest = sha256(png);
                if (trial == 0) {
                    outputs.put(method, digest);
                } else {
                    assertEquals(outputs.get(method), digest);
                    results.append(trial).append(',').append(method).append(',').append(elapsed)
                            .append(',').append(digest).append('\n');
                }
            }
        }
        Files.writeString(output.resolve("timings.csv"), results);
        System.out.println("Fusion replay output " + output.toAbsolutePath());
    }

    private static void merge(FocusFusion method, List<Path> frames, Path png) throws Exception {
        var first = ImageIO.read(frames.getFirst().toFile());
        var accumulator = method.accumulator(first);
        accumulator.add(first);
        for (int i = 1; i < frames.size(); i++) {
            accumulator.add(ImageIO.read(frames.get(i).toFile()));
        }
        assertTrue(ImageIO.write(accumulator.image(), "png", png.toFile()));
    }

    private static String sha256(Path path) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)));
    }
}
