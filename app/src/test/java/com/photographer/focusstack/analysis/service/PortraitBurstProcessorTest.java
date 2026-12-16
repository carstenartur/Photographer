package com.photographer.focusstack.analysis.service;

import com.photographer.focusstack.ai.local.YuNet;
import com.photographer.focusstack.ai.local.YuNet.Point;
import com.photographer.focusstack.analysis.service.PortraitProcessor.Shot;
import com.photographer.focusstack.camera.service.FrameDataStore.OriginalFrame;
import com.photographer.focusstack.face.analysis.PortraitFusion.InvalidPortrait;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PortraitBurstProcessorTest {
    @TempDir Path temp;
    private final RawDecodeBudget budget = new RawDecodeBudget(1, 150L << 20);
    private final PortraitProcessor processor = new PortraitProcessor(new StackFileProcessor(budget), budget);

    private Shot write(String name, int focus, double ev) throws IOException {
        var image = new BufferedImage(180, 200, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 200; y++) {
            for (int x = 0; x < 180; x++) {
                int level = (int) (90 + ev * 32 + 25 * Math.sin(1.6 * x) + 10 * Math.cos(.12 * y));
                image.setRGB(x, y, level * 0x10101);
            }
        }
        var file = temp.resolve(name);
        assertTrue(ImageIO.write(image, "png", file.toFile()));
        return new Shot(new OriginalFrame(name, file), focus, ev);
    }

    @Test
    void reportsOnlyFreshFramesAndWritesNativeSixteenBitImages() throws IOException {
        var person = new YuNet.Face(.96, new Point(68, 87), new Point(112, 87),
                new Point(90, 110), new Point(73, 128), new Point(107, 128));
        var json = new ObjectMapper();
        var output = temp.resolve("result.zip");
        // Only landmark inference is mocked. Images travel through the real file-backed path.
        try (var detector = mockConstruction(YuNet.class, (mock, context) ->
                when(mock.detect(any())).thenReturn(List.of(person)))) {
            var probe = processor.measure(List.of(write("calibration.png", 9, 0))).getFirst();
            assertEquals(44, probe.eyeSpan());
            assertTrue(probe.areas().containsKey("NECK"));
            Files.delete(temp.resolve("calibration.png"));
            processor.renderBurst(List.of(write("a.png", 0, 0), write("b.png", 1, 1)), output, json);
        }
        try (var zip = new ZipFile(output.toFile())) {
            for (String name : List.of("portrait.png", "portrait.tiff")) {
                try (var stream = zip.getInputStream(zip.getEntry(name))) {
                    assertEquals(16, ImageIO.read(stream).getColorModel().getComponentSize(0));
                }
            }
            try (var stream = zip.getInputStream(zip.getEntry("report.json"))) {
                var report = json.readTree(stream);
                assertEquals(2, report.required("frames").size());
                assertEquals(1, report.get("frames").get(1).required("focus").asInt());
                assertEquals(1, report.get("frames").get(1).required("ev").asDouble());
                assertEquals(9, report.required("focusAreas").size());
                assertFalse(report.toString().contains(temp.toString()));
            }
        }
    }

    @Test
    void calibratedPeakCanSupportRepeatedSharpPatchesButFlagsALostPeak() throws IOException {
        var person = new YuNet.Face(.96, new Point(68, 87), new Point(112, 87),
                new Point(90, 110), new Point(73, 128), new Point(107, 128));
        var json = new ObjectMapper();
        var output = temp.resolve("reduced.zip");
        var frames = List.of(write("first.png", 0, 0), write("second.png", 1, 0));
        try (var detector = mockConstruction(YuNet.class, (mock, context) ->
                when(mock.detect(any())).thenReturn(List.of(person)))) {
            var probe = processor.measure(frames).getFirst();
            double nose = probe.areas().get("NOSE").detail();
            double neck = probe.areas().get("NECK").detail();
            processor.renderBurst(frames, output, json, Map.of("NOSE", nose, "NECK", 2 * neck));
        }
        try (var zip = new ZipFile(output.toFile());
             var stream = zip.getInputStream(zip.getEntry("report.json"))) {
            var areas = json.readTree(stream).required("focusAreas");
            assertEquals("RETAINED", areas.get(0).required("state").asString());
            assertEquals("SOFT", areas.get(8).required("state").asString());
        }
    }

    @Test
    void rejectsUnusableInputsBeforeCreatingABundle() throws IOException {
        var source = write("sample.png", 0, 0);
        var bundle = temp.resolve("result.zip");
        assertThrows(InvalidPortrait.class, () -> processor.renderBurst(List.of(source), bundle, new ObjectMapper()));
        assertThrows(InvalidPortrait.class, () -> processor.measure(List.of(new Shot(source.original(), 0, Double.NaN))));
        assertThrows(InvalidPortrait.class, () -> processor.measure(List.of(source)));
        assertFalse(Files.exists(bundle));
    }
}
