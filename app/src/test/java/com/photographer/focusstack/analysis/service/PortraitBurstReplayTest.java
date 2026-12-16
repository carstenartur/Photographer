package com.photographer.focusstack.analysis.service;

import com.photographer.focusstack.analysis.service.PortraitProcessor.Probe;
import com.photographer.focusstack.analysis.service.PortraitProcessor.Shot;
import com.photographer.focusstack.camera.service.FrameDataStore.OriginalFrame;
import com.photographer.focusstack.face.analysis.PortraitFusion.InvalidPortrait;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import tools.jackson.databind.ObjectMapper;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.*;

/** Offline replay on public focus sweeps. Simulated EV cannot restore sensor data or measure camera latency. */
@EnabledIfSystemProperty(named = "portrait.burst.data", matches = ".+")
public class PortraitBurstReplayTest {
    private final Path data = Path.of(System.getProperty("portrait.burst.data"));
    private final ObjectMapper json = new ObjectMapper();
    private final RawDecodeBudget budget = new RawDecodeBudget(2, 256L << 20);
    private final PortraitProcessor processor = new PortraitProcessor(new StackFileProcessor(budget), budget);

    @Test
    void replayPublicFocusSweepsWithSimulatedExposures() throws IOException {
        for (String scene : List.of("scene6", "scene7", "st14")) {
            Path directory = Files.createDirectories(Path.of("target/portrait-burst", scene));
            var shots = new ArrayList<Shot>();
            var measurements = new LinkedHashMap<String, Probe>();
            var rejected = new LinkedHashMap<String, String>();
            for (int focus = 0; focus < 8; focus++) {
                Path source = data.resolve(scene.equals("st14") ? "inputs/st14/" + focus + ".png"
                        : "focus-scenes/" + scene + "/frame" + focus + ".jpg");
                var original = ImageIO.read(source.toFile());
                for (int ev : new int[]{-1, 0, 1}) {
                    String name = "f" + focus + "-ev" + ev + ".png";
                    Path path = directory.resolve(name);
                    assertTrue(ImageIO.write(simulate(original, ev), "png", path.toFile()));
                    var shot = new Shot(new OriginalFrame(name, path), focus, ev);
                    try {
                        measurements.put(name, processor.measure(List.of(shot)).getFirst());
                        shots.add(shot);
                    } catch (InvalidPortrait unusable) {
                        rejected.put(name, unusable.getMessage());
                    }
                }
            }
            Files.write(directory.resolve("measurements.json"), json.writeValueAsBytes(measurements));
            Files.write(directory.resolve("rejected.json"), json.writeValueAsBytes(rejected));
            assertTrue(shots.stream().map(Shot::focus).distinct().count() > 1, scene);
            assertTrue(shots.stream().map(Shot::ev).distinct().count() > 1, scene);
            Path bundle = directory.resolve("portrait.zip");
            Files.deleteIfExists(directory.resolve("report.json"));
            Files.deleteIfExists(bundle);
            try {
                processor.renderBurst(shots, bundle, json);
            } catch (InvalidPortrait insufficient) {
                assertEquals("No reliable eye detail in the final series", insufficient.getMessage());
                Files.writeString(directory.resolve("rejection.txt"), insufficient.getMessage());
                continue;
            }
            Files.deleteIfExists(directory.resolve("rejection.txt"));
            try (var zip = new ZipFile(bundle.toFile())) {
                try (var in = zip.getInputStream(zip.getEntry("report.json"))) {
                    var report = json.readTree(in);
                    assertEquals(9, report.required("focusAreas").size());
                    assertEquals(shots.size(), report.required("frames").size());
                    Files.write(directory.resolve("report.json"), json.writeValueAsBytes(report));
                }
                try (var in = zip.getInputStream(zip.getEntry("portrait.png"))) {
                    assertEquals(16, ImageIO.read(in).getColorModel().getComponentSize(0));
                }
            }
        }
    }

    public static BufferedImage simulate(BufferedImage source, int ev) {
        var result = new BufferedImage(source.getWidth(), source.getHeight(), BufferedImage.TYPE_INT_RGB);
        int[] levels = new int[256];
        for (int i = 0; i < levels.length; i++) {
            double encoded = i / 255.;
            double linear = encoded <= .04045 ? encoded / 12.92 : Math.pow((encoded + .055) / 1.055, 2.4);
            double exposed = Math.min(1, Math.scalb(linear, ev));
            double display = exposed <= .0031308 ? 12.92 * exposed : 1.055 * Math.pow(exposed, 1 / 2.4) - .055;
            levels[i] = (int) Math.round(255 * display);
        }
        for (int y = 0; y < result.getHeight(); y++) {
            for (int x = 0; x < result.getWidth(); x++) {
                int rgb = source.getRGB(x, y);
                result.setRGB(x, y, levels[rgb & 255] | levels[rgb >> 8 & 255] << 8 | levels[rgb >> 16 & 255] << 16);
            }
        }
        return result;
    }
}
