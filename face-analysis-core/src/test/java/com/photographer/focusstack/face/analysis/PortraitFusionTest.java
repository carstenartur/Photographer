package com.photographer.focusstack.face.analysis;

import com.photographer.focusstack.face.analysis.PortraitFace.Point;
import com.photographer.focusstack.face.analysis.PortraitFusion.InvalidPortrait;
import com.photographer.focusstack.face.analysis.PortraitFusion.Settings;
import com.photographer.focusstack.face.analysis.PortraitFusion.Use;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;

import static org.junit.jupiter.api.Assertions.*;

class PortraitFusionTest {
    private static final PortraitFace FACE = face(0, 0);
    private static final Settings NEUTRAL = new Settings(0, 0, 70, false);

    private static PortraitFace face(double dx, double dy) {
        return new PortraitFace(new Point(88 + dx, 100 + dy), new Point(168 + dx, 100 + dy),
                new Point(128 + dx, 142 + dy), new Point(98 + dx, 180 + dy), new Point(158 + dx, 180 + dy));
    }

    private static BufferedImage testPattern(double dx, double dy) {
        var image = new BufferedImage(256, 256, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 256; y++) {
            for (int x = 0; x < 256; x++) {
                int grey = (int) Math.round(120 + 40 * Math.sin((x - dx) * .27) + 52 * Math.cos((y - dy) * .32));
                image.setRGB(x, y, grey * 0x10101);
            }
        }
        return image;
    }

    @Test
    void manualFinishProtectsExpressionAndBackground() {
        var original = testPattern(0, 0);
        var fusion = new PortraitFusion(original, FACE, new Settings(100, 45, 80, false));
        var donor = testPattern(2, 1);
        donor.setRGB(90, 101, 0xffffff);
        assertEquals(Use.CONTRIBUTED, fusion.add(donor, face(2, 1)));
        var result = fusion.finish();
        assertTrue(result.blendedPixels() > 10000);
        for (Point p : new Point[]{FACE.left(), FACE.right(), FACE.mouthLeft(), FACE.mouthRight(), new Point(10, 10)}) {
            int x = (int) p.x(), y = (int) p.y();
            assertEquals(original.getRGB(x, y), result.image().getRGB(x, y));
        }
        assertNotEquals(original.getRGB(128, 42), result.image().getRGB(128, 42));
    }

    @Test
    void incompatibleFramesDoNotModifyNeutralResult() {
        var original = testPattern(0, 0);
        var fusion = new PortraitFusion(original, FACE, NEUTRAL);
        assertEquals(Use.NO_FACE, fusion.add(original, null));
        assertEquals(Use.POSE, fusion.add(original, face(42, 0)));
        assertEquals(Use.MOTION, fusion.add(new BufferedImage(256, 256, BufferedImage.TYPE_INT_RGB), FACE));
        assertThrows(InvalidPortrait.class, () -> fusion.add(original.getSubimage(0, 0, 128, 128), FACE));
        var result = fusion.finish();
        assertEquals(0, result.blendedPixels());
        assertArrayEquals(original.getRGB(0, 0, 256, 256, null, 0, 256),
                result.image().getRGB(0, 0, 256, 256, null, 0, 256));
    }

    @Test
    void rejectsNewEdgesInAnOtherwiseMatchingImage() {
        var original = testPattern(0, 0);
        var donor = testPattern(0, 0);
        for (int y = 36; y < 70; y++) donor.setRGB(130, y, 0xffffff);
        var fusion = new PortraitFusion(original, FACE, NEUTRAL);
        assertEquals(Use.CONTRIBUTED, fusion.add(donor, FACE));
        assertTrue(fusion.finish().rejectedEdges() > 0);
    }

    @Test
    void requiresTwoDifferentNonzeroHalfPixelPhases() {
        var original = testPattern(0, 0);
        var fusion = new PortraitFusion(original, FACE, new Settings(0, 0, 70, true));
        fusion.add(original, FACE);
        fusion.add(original, FACE);
        assertThrows(InvalidPortrait.class, fusion::finish);
        fusion.add(testPattern(.5, 0), face(.5, 0));
        assertThrows(InvalidPortrait.class, fusion::finish);
        fusion.add(testPattern(0, .5), face(0, .5));
        var result = fusion.finish().image();
        assertEquals(512, result.getWidth());
        assertEquals(512, result.getHeight());
        assertEquals(original.getRGB(88, 100), result.getRGB(176, 200));
    }

    @Test
    void rejectsInvalidSettingsAndInadequateLandmarks() {
        assertThrows(InvalidPortrait.class, () -> new Settings(101, 0, 70, false));
        assertThrows(InvalidPortrait.class, () -> new Settings(0, -51, 70, false));
        assertThrows(InvalidPortrait.class, () -> new Settings(0, 0, 0, true));
        assertFalse(face(-100, 0).usable(256, 256));
        var image = testPattern(0, 0);
        assertTrue(FACE.score(image) > 0);
        assertEquals(Use.DISABLED, new PortraitFusion(image, FACE, new Settings(0, 0, 0, false)).add(image, FACE));
    }

    @Test
    void renderBothModesWithSubByteDetail() throws java.io.IOException {
        var anchor = PortraitSamples.create(256, 256);
        var donor = PortraitSamples.create(256, 256);
        var pattern = testPattern(0, 0);
        for (int y = 0; y < 256; y++) {
            for (int x = 0; x < 256; x++) {
                int level = (pattern.getRGB(x, y) & 255) * 257;
                for (int c = 0; c < 3; c++) {
                    anchor.getRaster().setSample(x, y, c, level + c + 1);
                    donor.getRaster().setSample(x, y, c, level + c + 90);
                }
            }
        }
        var fusion = new PortraitFusion(anchor, FACE, NEUTRAL);
        assertEquals(Use.CONTRIBUTED, fusion.add(donor, FACE));
        var result = fusion.finish().image();
        assertTrue(result.getRaster().getSample(128, 128, 0) > anchor.getRaster().getSample(128, 128, 0));
        var settings = new Settings(0, 0, 100, false, true, java.util.Map.of());
        var stack = new PortraitFocusStack(anchor, FACE, settings, 1);
        stack.add(donor, FACE, 2);
        for (var image : java.util.List.of(result, stack.finish().result().image())) {
            for (String format : new String[]{"PNG", "TIFF"}) {
                var bytes = new java.io.ByteArrayOutputStream();
                assertTrue(javax.imageio.ImageIO.write(image, format, bytes));
                var decoded = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(bytes.toByteArray()));
                assertEquals(16, decoded.getColorModel().getComponentSize(0));
                assertArrayEquals(anchor.getRaster().getPixel(0, 0, (int[]) null),
                        decoded.getRaster().getPixel(0, 0, (int[]) null));
            }
        }
    }
}
