package com.photographer.focusstack.analysis.service;

import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.awt.image.DataBuffer;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.HashSet;

import static org.junit.jupiter.api.Assertions.*;

class DepthRefocusTest {
    @Test
    void preservesEveryRgb16SampleInFocusAndWhereDepthIsUnknown() {
        int width = 37, height = 29, n = width * height;
        short[] rgb = new short[3 * n];
        float[] depth = filled(n, 2), confidence = filled(n, 1);
        for (int p = 0; p < n; p++) {
            rgb[3 * p] = (short) (12000 + p);
            rgb[3 * p + 1] = (short) (40000 - 3 * p);
            rgb[3 * p + 2] = (short) (p * 59);
            if (p % 3 == 0) depth[p] = Float.NaN;
            if (p % 3 == 1) confidence[p] = 0;
        }
        short[] original = rgb.clone();
        float[] depths = depth.clone(), confidences = confidence.clone();
        var result = DepthRefocus.render(width, height, rgb, depth, confidence, 2, 4);
        assertRgb16(result);
        assertSamples(rgb, result);
        assertArrayEquals(original, rgb);
        assertArrayEquals(depths, depth);
        assertArrayEquals(confidences, confidence);
    }

    @Test
    void blurredPhotoKeepsLowBitsAndRoundTripsThroughRgb16Png() throws Exception {
        int width = 513, height = 5, n = width * height;
        short[] rgb = new short[3 * n];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int p = 3 * (y * width + x);
                rgb[p] = (short) (12000 + x);
                rgb[p + 1] = (short) (40000 + 7 * x);
                rgb[p + 2] = (short) (55000 - 3 * x);
            }
        }
        var result = DepthRefocus.render(width, height, rgb, filled(n, 3), filled(n, 1), 1, 4);
        assertRgb16(result);
        var levels = new HashSet<Integer>();
        for (int x = 8; x < width - 8; x++) levels.add(result.getRaster().getSample(x, 2, 0));
        assertTrue(levels.size() > 256, "Blurred output must retain more than 256 levels per channel");
        assertTrue(levels.stream().anyMatch(value -> value % 257 != 0), "RGB8 values expanded to 16 bits are insufficient");
        var bytes = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(result, "PNG", bytes));
        var reread = ImageIO.read(new ByteArrayInputStream(bytes.toByteArray()));
        assertRgb16(reread);
        assertArrayEquals(result.getRaster().getPixels(0, 0, width, height, (int[]) null),
                reread.getRaster().getPixels(0, 0, width, height, (int[]) null));
    }

    @Test
    void separateDepthSurfacesDoNotCreateBrightHalosOnTheDarkSide() {
        int width = 80, height = 31, split = 33, n = width * height;
        short[] rgb = new short[3 * n];
        float[] depth = filled(n, 4);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int p = y * width + x;
                int value = x < split ? 65535 : 8193;
                depth[p] = x < split ? 1 : 4;
                Arrays.fill(rgb, 3 * p, 3 * p + 3, (short) value);
            }
        }
        var result = DepthRefocus.render(width, height, rgb, depth, filled(n, 1), 1, 4);
        assertSamples(rgb, result);
        // The old cross-surface box gather necessarily pulls the bright side into this pixel.
        double box = (4 * 65535.0 + 5 * 8193.0) / 9;
        assertTrue(box - result.getRaster().getSample(split, 15, 0) > 20000);
    }

    @Test
    void increasingPlaneSeparationSpreadsAnImpulseFurther() {
        int side = 41, n = side * side;
        short[] rgb = new short[3 * n];
        int centre = (side / 2) * side + side / 2;
        Arrays.fill(rgb, 3 * centre, 3 * centre + 3, (short) 65535);
        var close = DepthRefocus.render(side, side, rgb, filled(n, 2), filled(n, 1), 1, 5);
        var distant = DepthRefocus.render(side, side, rgb, filled(n, 4), filled(n, 1), 1, 5);
        assertTrue(distant.getRaster().getSample(20, 20, 0) < close.getRaster().getSample(20, 20, 0));
        assertTrue(secondMoment(distant) > 5 * secondMoment(close));
        assertEquals(1, linearEnergy(close), 0.002);
        assertEquals(1, linearEnergy(distant), 0.002);
        assertEquals(0, close.getRaster().getSample(24, 20, 0));
        assertTrue(distant.getRaster().getSample(24, 20, 0) > 0);
    }

    @Test
    void averagesLightInsteadOfEncodedSrgbValues() {
        int width = 41, height = 23, n = width * height;
        short[] rgb = new short[3 * n];
        for (int p = 0; p < n; p++) Arrays.fill(rgb, 3 * p, 3 * p + 3,
                (short) (p % width % 2 == 0 ? 65535 : 0));
        var result = DepthRefocus.render(width, height, rgb, filled(n, 4), filled(n, 1), 1, 5);
        int value = result.getRaster().getSample(20, 11, 0);
        assertTrue(value > 47000 && value < 49000,
                "Equal black and white light should encode near 48192, not 32768: " + value);
    }

    @Test
    void uncertainAndInvalidNeighboursCannotBleedIntoAKnownSurface() {
        int width = 21, height = 11, n = width * height;
        short[] rgb = new short[3 * n];
        Arrays.fill(rgb, (short) 8193);
        float[] depth = filled(n, 3), confidence = filled(n, 1);
        int[] unknown = {5 * width + 8, 5 * width + 9, 5 * width + 10, 5 * width + 11,
                5 * width + 12, 5 * width + 13, 5 * width + 14};
        depth[unknown[0]] = Float.NaN;
        depth[unknown[1]] = 0;
        depth[unknown[2]] = 6;
        confidence[unknown[3]] = 0;
        confidence[unknown[4]] = Float.POSITIVE_INFINITY;
        confidence[unknown[5]] = Float.NaN;
        confidence[unknown[6]] = 2;
        for (int p : unknown) Arrays.fill(rgb, 3 * p, 3 * p + 3, (short) 65535);
        var result = DepthRefocus.render(width, height, rgb, depth, confidence, 1, 5);
        assertSamples(rgb, result);
    }

    @Test
    void normalizedTruncatedSupportPreservesFlatColourAtBordersAndOnTinyImages() {
        for (int[] size : new int[][] {{1, 1}, {1, 9}, {3, 2}, {29, 19}}) {
            int n = size[0] * size[1];
            short[] rgb = new short[3 * n];
            for (int p = 0; p < n; p++) {
                rgb[3 * p] = (short) 65535;
                rgb[3 * p + 1] = 1;
                rgb[3 * p + 2] = (short) 32769;
            }
            assertSamples(rgb, DepthRefocus.render(size[0], size[1], rgb,
                    filled(n, 9), filled(n, 1), 1, 10));
        }
    }

    @Test
    void confidenceThresholdDoesNotSwitchAnImpulseOrItsNeighboursAbruptly() {
        int side = 25, n = side * side, centre = (side / 2) * side + side / 2;
        short[] rgb = new short[3 * n];
        Arrays.fill(rgb, 3 * centre, 3 * centre + 3, (short) 65535);
        float[] depth = filled(n, 4), confidence = filled(n, 1);
        int[] centreValues = new int[5], neighbourValues = new int[5];
        float[] levels = {0.0999f, 0.1f, 0.1001f, 0.3f, 0.5f};
        for (int i = 0; i < levels.length; i++) {
            confidence[centre] = levels[i];
            var result = DepthRefocus.render(side, side, rgb, depth, confidence, 1, 5);
            centreValues[i] = result.getRaster().getSample(side / 2, side / 2, 0);
            neighbourValues[i] = result.getRaster().getSample(side / 2 + 1, side / 2, 0);
        }
        assertEquals(65535, centreValues[0]);
        assertEquals(65535, centreValues[1]);
        assertTrue(Math.abs(centreValues[2] - centreValues[1]) <= 1,
                "Crossing 10% confidence must not suddenly apply the full blur");
        assertTrue(Math.abs(neighbourValues[2] - neighbourValues[1]) <= 1,
                "A neighbour crossing 10% must enter the blur support continuously");
        assertTrue(centreValues[3] < centreValues[2]);
        assertTrue(centreValues[4] < centreValues[3]);
        assertTrue(neighbourValues[4] > neighbourValues[3]);
    }

    @Test
    void confidenceAboveTheTransitionPreservesTheFullBlurAndItsRgb16Precision() {
        int width = 29, height = 19, n = width * height;
        short[] rgb = new short[3 * n];
        for (int p = 0; p < n; p++) {
            rgb[3 * p] = (short) (12007 + p * 13);
            rgb[3 * p + 1] = (short) (p % 2 == 0 ? 65521 : 10003);
            rgb[3 * p + 2] = (short) (40009 - p * 17);
        }
        float[] depth = filled(n, 4);
        var transitionEnd = DepthRefocus.render(width, height, rgb, depth, filled(n, 0.5f), 1, 5);
        var certain = DepthRefocus.render(width, height, rgb, depth, filled(n, 1), 1, 5);
        assertRgb16(transitionEnd);
        assertArrayEquals(certain.getRaster().getPixels(0, 0, width, height, (int[]) null),
                transitionEnd.getRaster().getPixels(0, 0, width, height, (int[]) null));
        assertTrue(Math.abs(transitionEnd.getRaster().getSample(14, 9, 1)
                - (rgb[3 * (9 * width + 14) + 1] & 0xffff)) > 10000,
                "The confidence transition must retain full defocus for reliable depth");
    }

    @Test
    void rejectsMismatchedArraysAndInvalidPlaneSelection() {
        assertThrows(IllegalArgumentException.class,
                () -> DepthRefocus.render(0, 1, new short[0], new float[0], new float[0], 1, 1));
        assertThrows(IllegalArgumentException.class,
                () -> DepthRefocus.render(1, 1, new short[2], new float[1], new float[1], 1, 1));
        assertThrows(IllegalArgumentException.class,
                () -> DepthRefocus.render(1, 1, new short[3], new float[1], new float[1], 0, 1));
        assertThrows(IllegalArgumentException.class,
                () -> DepthRefocus.render(1, 1, new short[3], new float[1], new float[1], 2, 1));
    }

    private static float[] filled(int length, float value) {
        float[] result = new float[length];
        Arrays.fill(result, value);
        return result;
    }

    private static void assertRgb16(BufferedImage image) {
        assertEquals(DataBuffer.TYPE_USHORT, image.getRaster().getTransferType());
        assertArrayEquals(new int[] {16, 16, 16}, image.getColorModel().getComponentSize());
        assertTrue(image.getColorModel().getColorSpace().isCS_sRGB());
        assertFalse(image.getColorModel().hasAlpha());
    }

    private static void assertSamples(short[] expected, BufferedImage image) {
        int[] actual = image.getRaster().getPixels(0, 0, image.getWidth(), image.getHeight(), (int[]) null);
        assertEquals(expected.length, actual.length);
        for (int i = 0; i < expected.length; i++) assertEquals(expected[i] & 0xffff, actual[i], "sample " + i);
    }

    private static double linear(int value) {
        double encoded = value / 65535.0;
        return encoded <= 0.04045 ? encoded / 12.92 : Math.pow((encoded + 0.055) / 1.055, 2.4);
    }

    private static double linearEnergy(BufferedImage image) {
        double total = 0;
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) total += linear(image.getRaster().getSample(x, y, 0));
        }
        return total;
    }

    private static double secondMoment(BufferedImage image) {
        double total = 0;
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                int dx = x - image.getWidth() / 2, dy = y - image.getHeight() / 2;
                total += (dx * dx + dy * dy) * linear(image.getRaster().getSample(x, y, 0));
            }
        }
        return total;
    }
}
