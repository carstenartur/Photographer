package com.photographer.focusstack.observer.service;

import com.photographer.focusstack.ai.VisionContext;
import com.photographer.focusstack.ai.VisionProvider;
import com.photographer.focusstack.ai.VisionResult;
import com.photographer.focusstack.observer.bird.BirdTriggerSettings;
import com.photographer.focusstack.observer.events.BoundingBox;
import com.photographer.focusstack.observer.events.RegionOfInterest;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class BirdFrameAnalyzerTest {
    @Test
    void cropsActualOffCentrePixelsBeforeInferenceAndMapsBoxesToFullImage() throws Exception {
        VisionProvider provider = mock(VisionProvider.class);
        when(provider.detectObjects(any(), any())).thenAnswer(invocation -> {
            BufferedImage crop = ImageIO.read(new ByteArrayInputStream(invocation.getArgument(0)));
            assertEquals(100, crop.getWidth());
            assertEquals(100, crop.getHeight());
            assertEquals(Color.RED.getRGB(), crop.getRGB(50, 50));
            return detected(new BoundingBox(.1, .2, .5, .4, "bird", .9));
        });
        BufferedImage frame = new BufferedImage(400, 200, BufferedImage.TYPE_INT_RGB);
        var graphics = frame.createGraphics();
        graphics.setColor(Color.RED);
        graphics.fillRect(200, 50, 100, 100);
        graphics.dispose();
        var settings = new BirdTriggerSettings(new RegionOfInterest(.5, .25, .25, .5, "perch"),
                .5, .19, 500, 5, 3);
        var result = new BirdFrameAnalyzer(provider).analyze(png(frame), settings);
        var box = result.boxes().getFirst();
        assertEquals(.525, box.x(), 1e-9);
        assertEquals(.35, box.y(), 1e-9);
        assertEquals(.125, box.width(), 1e-9);
        assertEquals(.2, box.height(), 1e-9);
        assertEquals(400, ImageIO.read(new ByteArrayInputStream(result.previewJpeg())).getWidth());
    }

    @Test
    void filtersConfidenceAreaOtherClassesAndMalformedBoxes() throws Exception {
        VisionProvider provider = mock(VisionProvider.class);
        when(provider.detectObjects(any(), any())).thenReturn(detected(
                new BoundingBox(0, 0, .1, .1, "bird", .2),
                new BoundingBox(0, 0, .001, .001, "bird", .9),
                new BoundingBox(0, 0, .5, .5, "cat", .9),
                new BoundingBox(Double.NaN, 0, .5, .5, "bird", .9)));
        assertTrue(new BirdFrameAnalyzer(provider).analyze(jpeg(1), BirdTriggerSettings.defaults()).boxes().isEmpty());
    }

    @Test
    void malformedInputAndProviderFailureAreNotSuccessfulEmptyFrames() {
        VisionProvider provider = mock(VisionProvider.class);
        BirdFrameAnalyzer analyzer = new BirdFrameAnalyzer(provider);
        assertThrows(Exception.class, () -> analyzer.analyze(new byte[]{1, 2, 3}, BirdTriggerSettings.defaults()));
        verifyNoInteractions(provider);
        when(provider.detectObjects(any(), any())).thenReturn(VisionResult.error("local-bird", "object_detection", "failed"));
        assertThrows(Exception.class, () -> analyzer.analyze(jpeg(2), BirdTriggerSettings.defaults()));
    }

    @Test
    void rejectsTruncatedJpegBeforeReencodingCanHideDecoderWarnings() throws Exception {
        byte[] complete = jpeg(4);
        byte[] truncated = java.util.Arrays.copyOf(complete, complete.length - 2);
        assertThrows(java.io.IOException.class, () -> BirdFrameAnalyzer.decode(truncated));
    }

    static VisionResult detected(BoundingBox... boxes) {
        return new VisionResult("local-bird", "test-model", "object_detection", "bird", List.of(), .9,
                "Bird, species unknown", List.of(boxes), null, 1, true, null);
    }

    static byte[] jpeg(int marker) throws Exception {
        BufferedImage image = new BufferedImage(80, 60, BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics();
        graphics.setColor(new Color(marker % 255, (marker * 40) % 255, 100));
        graphics.fillRect(0, 0, 80, 60);
        graphics.dispose();
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(image, "jpg", bytes);
        return bytes.toByteArray();
    }

    private static byte[] png(BufferedImage image) throws Exception {
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(image, "png", bytes);
        return bytes.toByteArray();
    }

    @Test
    void filterDetectionsBeforeTriggering(@org.junit.jupiter.api.io.TempDir java.nio.file.Path root) throws Exception {
        var blue = new BufferedImage(64, 64, BufferedImage.TYPE_INT_RGB);
        var black = new BufferedImage(64, 64, BufferedImage.TYPE_INT_RGB);
        var g = blue.createGraphics();
        g.setColor(Color.BLUE);
        g.fillRect(0, 0, 64, 64);
        g.dispose();
        for (String name : List.of("blue", "black")) {
            var dir = java.nio.file.Files.createDirectory(root.resolve(name));
            for (int i = 0; i < 2; i++) {
                ImageIO.write(name.equals("blue") ? blue : black, "PNG", dir.resolve(i + ".png").toFile());
            }
        }
        var gallery = new SpeciesGallery(root);
        assertThrows(IllegalArgumentException.class, () -> gallery.validate("missing"));
        var provider = mock(VisionProvider.class);
        when(provider.detectObjects(any(), any())).thenReturn(detected(new BoundingBox(0, 0, 1, 1, "bird", .95)));
        var analyzer = new BirdFrameAnalyzer(provider, gallery);
        var settings = new BirdTriggerSettings(BirdTriggerSettings.defaults().roi(), .5, .01, 500, 5, 3, "blue");
        assertEquals("blue", analyzer.analyze(png(blue), settings).boxes().getFirst().label());
        assertTrue(analyzer.analyze(png(black), settings).boxes().isEmpty());
        assertFalse(analyzer.analyze(png(black), BirdTriggerSettings.defaults()).boxes().isEmpty());
        var paint = blue.createGraphics();
        paint.setColor(Color.BLACK);
        paint.fillRect(0, 0, 32, 64);
        paint.dispose();
        assertTrue(analyzer.analyze(png(blue), settings).boxes().isEmpty());
    }
}
