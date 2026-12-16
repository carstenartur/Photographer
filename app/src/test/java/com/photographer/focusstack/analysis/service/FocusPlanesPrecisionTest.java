package com.photographer.focusstack.analysis.service;

import com.photographer.focusstack.analysis.service.SeriesProcessor.Mode;
import org.junit.jupiter.api.Test;

import java.awt.Transparency;
import java.awt.color.ColorSpace;
import java.awt.image.BufferedImage;
import java.awt.image.ComponentColorModel;
import java.awt.image.DataBuffer;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

class FocusPlanesPrecisionTest {
    @Test
    void selectedRgb16PhotoKeepsLowBitsAndChildRasterCoordinates() {
        int width = 73, height = 51;
        var sharp = rgb16(width + 9, height + 7).getSubimage(5, 3, width, height);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                boolean bright = (x + y) % 2 == 0;
                int variation = (3 * x + 5 * y) % 97;
                sharp.getRaster().setPixel(x, y, new int[] {
                        (bright ? 54001 : 10003) + variation,
                        (bright ? 43009 : 17011) + variation,
                        (bright ? 62021 : 5013) + variation});
            }
        }
        var planes = new FocusPlanes(width, height, true, true, false);
        planes.add(flat(width, height, 30011));
        planes.add(sharp);
        var result = planes.render(Mode.REFOCUS, 2);
        assertRgb16(result);
        assertArrayEquals(sharp.getRaster().getPixels(12, 12, width - 24, height - 24, (int[]) null),
                result.getRaster().getPixels(12, 12, width - 24, height - 24, (int[]) null));
        assertEquals(255, planes.render(Mode.DEPTH, 1).getRGB(35, 25) & 255);
    }

    @Test
    void sourceSelectionCanRetainContrastBelowOneRgb8Step() {
        int width = 39, height = 31;
        var first = flat(width, height, 30001);
        var subtle = rgb16(width, height);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int value = 30001 + ((x + y) % 2 == 0 ? 7 : -7);
                subtle.getRaster().setPixel(x, y, new int[] {value, value, value});
            }
        }
        // RGB8 conversion removes every distinction in this control.
        assertArrayEquals(first.getRGB(0, 0, width, height, null, 0, width),
                subtle.getRGB(0, 0, width, height, null, 0, width));
        var planes = new FocusPlanes(width, height, true, true, false);
        planes.add(first);
        planes.add(subtle);
        var result = planes.render(Mode.REFOCUS, 2);
        assertRgb16(result);
        assertArrayEquals(subtle.getRaster().getPixels(8, 8, width - 16, height - 16, (int[]) null),
                result.getRaster().getPixels(8, 8, width - 16, height - 16, (int[]) null));
        assertEquals(0, planes.render(Mode.DEPTH, 1).getRGB(20, 15) & 255,
                "Tiny contrast may retain photographic samples without asserting confident depth");
    }

    @Test
    void tiedAndTexturelessEvidenceStaysUnknownAfterSmoothing() {
        int width = 61, height = 43;
        var textured = texture(width, height);
        var tied = new FocusPlanes(width, height, true, true, false);
        tied.add(textured);
        tied.add(textured);
        assertBlack(tied.render(Mode.DEPTH, 1));
        assertBlack(tied.render(Mode.CONFIDENCE, 1));
        assertArrayEquals(textured.getRaster().getPixels(0, 0, width, height, (int[]) null),
                tied.render(Mode.REFOCUS, 2).getRaster().getPixels(0, 0, width, height, (int[]) null));

        var first = flat(width, height, 19003);
        var textureless = new FocusPlanes(width, height, true, true, false);
        textureless.add(first);
        textureless.add(flat(width, height, 41007));
        assertBlack(textureless.render(Mode.DEPTH, 1));
        assertBlack(textureless.render(Mode.CONFIDENCE, 1));
        assertArrayEquals(first.getRaster().getPixels(0, 0, width, height, (int[]) null),
                textureless.render(Mode.REFOCUS, 2).getRaster().getPixels(0, 0, width, height, (int[]) null));
    }

    @Test
    void resolvesASurfaceBoundaryWithinOneFormerTwelvePixelCell() {
        int width = 73, height = 51, boundary = 29;
        var planes = new FocusPlanes(width, height, true, true, false);
        for (int plane = 1; plane <= 2; plane++) {
            var image = rgb16(width, height);
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    boolean left = x < boundary;
                    int value = left ? 16001 : 48003;
                    if (left == (plane == 1)) value += (x + y) % 2 == 0 ? 7000 : -7000;
                    image.getRaster().setPixel(x, y, new int[] {value, value, value});
                }
            }
            planes.add(image);
        }
        float[] depth = planes.depthValues(), confidence = planes.confidenceValues();
        int left = 25 * width + 26, right = 25 * width + 32;
        assertTrue(confidence[left] >= 0.1f && confidence[right] >= 0.1f);
        assertTrue(depth[left] < 1.2f, "Near-side detail should keep its own plane: " + depth[left]);
        assertTrue(depth[right] > 1.8f, "Far-side detail should keep its own plane: " + depth[right]);
    }

    @Test
    void existingRegistrationImprovesShiftedRgb16DetailWithoutBlackCanvasEdges() {
        int width = 192, height = 144;
        var truth = texture(width, height);
        var reference = boxBlur(truth);
        var moving = shift(truth, 3, -2);
        int[] original = moving.getRaster().getPixels(0, 0, width, height, (int[]) null);
        var aligned = new FocusPlanes(width, height, true, true, true);
        var fixed = new FocusPlanes(width, height, true, true, false);
        for (var planes : new FocusPlanes[] {aligned, fixed}) {
            planes.add(reference);
            planes.add(moving);
        }
        var result = aligned.sharpImage();
        assertRgb16(result);
        assertEquals(1, aligned.adjustedFrames());
        assertEquals(0, fixed.adjustedFrames());
        double alignedError = error(truth, result, 16), fixedError = error(truth, fixed.sharpImage(), 16);
        assertTrue(alignedError < 0.65 * fixedError,
                "Registration should improve detail on the first canvas: " + alignedError + " vs " + fixedError);
        for (int x = 0; x < width; x++) {
            assertTrue(result.getRaster().getSample(x, 0, 0) > 1000);
            assertTrue(result.getRaster().getSample(x, height - 1, 0) > 1000);
        }
        for (int y = 0; y < height; y++) {
            assertTrue(result.getRaster().getSample(0, y, 0) > 1000);
            assertTrue(result.getRaster().getSample(width - 1, y, 0) > 1000);
        }
        assertTrue(Arrays.stream(result.getRaster().getPixels(16, 16, width - 32, height - 32, (int[]) null))
                .anyMatch(value -> value % 257 != 0));
        assertArrayEquals(original, moving.getRaster().getPixels(0, 0, width, height, (int[]) null));
    }

    @Test
    void rejectsUnsupportedPrecisionAndMismatchedFramesWithoutConsumingAPlane() {
        int width = 35, height = 27;
        var planes = new FocusPlanes(width, height, true, true, false);
        var first = flat(width, height, 30011);
        planes.add(first);
        assertThrows(IllegalArgumentException.class, () -> planes.add(rgb16(width + 1, height)));
        assertThrows(IllegalArgumentException.class,
                () -> planes.add(new BufferedImage(width, height, BufferedImage.TYPE_USHORT_GRAY)));
        var linear = new ComponentColorModel(ColorSpace.getInstance(ColorSpace.CS_LINEAR_RGB),
                false, false, Transparency.OPAQUE, DataBuffer.TYPE_USHORT);
        assertThrows(IllegalArgumentException.class,
                () -> planes.add(new BufferedImage(linear, linear.createCompatibleWritableRaster(width, height), false, null)));
        assertThrows(IllegalArgumentException.class,
                () -> planes.add(new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)));
        planes.add(first);
        assertThrows(IllegalArgumentException.class, () -> planes.render(Mode.REFOCUS, 3));
        assertArrayEquals(first.getRaster().getPixels(0, 0, width, height, (int[]) null),
                planes.render(Mode.REFOCUS, 1).getRaster().getPixels(0, 0, width, height, (int[]) null));
    }

    @Test
    void validatesEmptyAndSingleFrameStatesAndHandlesATinyFlatPair() {
        assertThrows(IllegalArgumentException.class, () -> new FocusPlanes(0, 3));
        assertThrows(IllegalArgumentException.class, () -> new FocusPlanes(3, -1));
        var planes = new FocusPlanes(1, 1, true, true, false);
        assertThrows(IllegalStateException.class, planes::sharpImage);
        assertThrows(IllegalArgumentException.class, () -> planes.render(Mode.DEPTH, 1));
        planes.add(flat(1, 1, 30011));
        assertThrows(IllegalStateException.class, () -> planes.render(Mode.DEPTH, 1));
        assertThrows(IllegalStateException.class, () -> planes.render(Mode.REFOCUS, 1));
        planes.add(flat(1, 1, 40013));
        assertBlack(planes.render(Mode.DEPTH, 1));
        assertEquals(30011, planes.render(Mode.REFOCUS, 2).getRaster().getSample(0, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> planes.render(Mode.REFOCUS, 0));
        assertThrows(IllegalArgumentException.class, () -> planes.render(Mode.REFOCUS, 3));
        assertThrows(IllegalArgumentException.class, () -> planes.render(Mode.BURST, 1));
    }

    private static BufferedImage rgb16(int width, int height) {
        var model = new ComponentColorModel(ColorSpace.getInstance(ColorSpace.CS_sRGB),
                false, false, Transparency.OPAQUE, DataBuffer.TYPE_USHORT);
        return new BufferedImage(model, model.createCompatibleWritableRaster(width, height), false, null);
    }

    private static BufferedImage flat(int width, int height, int value) {
        var image = rgb16(width, height);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) image.getRaster().setPixel(x, y, new int[] {value, value, value});
        }
        return image;
    }

    private static BufferedImage texture(int width, int height) {
        var image = rgb16(width, height);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int noise = Math.floorMod(173 * x + 711 * y + 17 * x * y, 3001) - 1500;
                int value = (int) Math.round(30000 + 9000 * Math.sin(0.07 * x + 0.002 * y * y)
                        + 7000 * Math.sin(0.09 * y + 0.0007 * x * x)
                        + 4000 * Math.sin(0.17 * x + 0.11 * y)) + noise;
                image.getRaster().setPixel(x, y, new int[] {value + 13, value + 117, value - 29});
            }
        }
        return image;
    }

    private static BufferedImage boxBlur(BufferedImage source) {
        int width = source.getWidth(), height = source.getHeight();
        var result = rgb16(width, height);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                for (int c = 0; c < 3; c++) {
                    int total = 0;
                    for (int v = -1; v <= 1; v++) {
                        for (int u = -1; u <= 1; u++) total += source.getRaster().getSample(
                                Math.clamp(x + u, 0, width - 1), Math.clamp(y + v, 0, height - 1), c);
                    }
                    result.getRaster().setSample(x, y, c, (total + 4) / 9);
                }
            }
        }
        return result;
    }

    private static BufferedImage shift(BufferedImage source, int dx, int dy) {
        int width = source.getWidth(), height = source.getHeight();
        var result = rgb16(width, height);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) result.getRaster().setPixel(x, y, source.getRaster().getPixel(
                    Math.clamp(x - dx, 0, width - 1), Math.clamp(y - dy, 0, height - 1), (int[]) null));
        }
        return result;
    }

    private static double error(BufferedImage expected, BufferedImage actual, int border) {
        double total = 0;
        long count = 0;
        for (int y = border; y < expected.getHeight() - border; y++) {
            for (int x = border; x < expected.getWidth() - border; x++) {
                total += Math.abs(expected.getRaster().getSample(x, y, 1) - actual.getRaster().getSample(x, y, 1));
                count++;
            }
        }
        return total / count;
    }

    private static void assertRgb16(BufferedImage image) {
        assertEquals(DataBuffer.TYPE_USHORT, image.getRaster().getTransferType());
        assertArrayEquals(new int[] {16, 16, 16}, image.getColorModel().getComponentSize());
    }

    private static void assertBlack(BufferedImage image) {
        assertTrue(Arrays.stream(image.getRGB(0, 0, image.getWidth(), image.getHeight(), null, 0, image.getWidth()))
                .allMatch(rgb -> (rgb & 0xffffff) == 0));
    }
}
