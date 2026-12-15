package com.photographer.focusstack.analysis.service;

import java.awt.color.ColorSpace;
import java.awt.image.BufferedImage;
import java.awt.image.DirectColorModel;
import java.util.Random;
import java.util.concurrent.Executors;
import java.util.function.IntBinaryOperator;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AdaptiveFocusFusionTest {
    @Test
    void packedAgesSaturateIndependentlyAndPadOnlyTheRowEnd() {
        for (int word = 0; word <= 0xffff; word++) {
            int expected = 0;
            for (int shift = 0; shift < 16; shift += 2) {
                expected |= Math.min(((word >>> shift) & 3) + 1, 3) << shift;
            }
            assertEquals((short) expected, AdaptiveFocusFusion.advanceAges((short) word));
        }
        var fusion = new AdaptiveFocusFusion(image(139, 128, (x, y) -> grey(x)), Runnable::run, 1);
        assertEquals(18 * 128, fusion.peakAge.length);
    }

    @Test
    void strongerForegroundDoesNotEraseDetailInFirstFourBackgroundColumns() {
        var near = image(96, 64, (x, y) -> grey(x < 48 ? 128 + 100 * sign(x) : 128));
        var far = image(96, 64, (x, y) -> grey(x < 48 ? 128 : 128 + 24 * sign(y)));
        var baseline = merge(FocusFusion.REGIONAL, near, far);
        assertEquals(baseline.getRGB(49, 20), baseline.getRGB(49, 21));
        for (var first : new BufferedImage[]{near, far}) {
            var result = merge(FocusFusion.ADAPTIVE, first, first == near ? far : near);
            for (int x = 48; x < 52; x++) {
                for (int y = 10; y < 54; y++) assertEquals(far.getRGB(x, y), result.getRGB(x, y));
            }
        }
    }

    @Test
    void detectsAnIsoluminantRedGreenPlaneBetweenSixtyFourFlatExposures() {
        var sharp = image(96, 64, (x, y) -> x % 2 == 0 ? 0xd40000 : 0x003f00);
        var flat = image(96, 64, (x, y) -> 0x6a2000);
        var fusion = FocusFusion.ADAPTIVE.accumulator(flat);
        for (int i = 0; i < 65; i++) fusion.add(i == 32 ? sharp : flat);
        var result = fusion.image();
        assertEquals(sharp.getRGB(40, 25), result.getRGB(40, 25));
        assertEquals(sharp.getRGB(41, 25), result.getRGB(41, 25));
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 3, 4, 8})
    void recoversOnePixelOffsetEvenWhenSamplingEveryOtherRowWouldAlias(int stripe) {
        for (int w : new int[]{96, 384}) {
            var first = image(w, w * 2 / 3, (x, y) -> grey(128 + 72 * sign(y / stripe)));
            var second = image(w, w * 2 / 3, (x, y) -> grey(128 + 72 * sign((y + 1) / stripe)));
            assertArrayEquals(pixels(first), pixels(merge(FocusFusion.ADAPTIVE, first, second)), "width " + w);
        }
    }

    @Test
    void estimatesScaleAndSubpixelTranslationDirectlyAgainstFirstExposure() {
        int w = 513, h = 343;
        var registration = new FocusRegistration(w, h);
        var first = target(w, h, 1, 0, 0);
        assertEquals(FocusRegistration.Mapping.IDENTITY, registration.estimate(pixels(first)));
        for (double[] truth : new double[][]{{1.027, 3.35, -2.62}, {0.958, -2.65, 2.25}, {1, 0.35, -0.65}}) {
            var frame = target(w, h, truth[0], truth[1], truth[2]);
            var map = registration.estimate(pixels(frame));
            assertEquals(truth[0], map.scale(), 0.001);
            assertEquals(truth[1], map.dx(), 0.12);
            assertEquals(truth[2], map.dy(), 0.12);
            var fusion = FocusFusion.ADAPTIVE.accumulator(first);
            fusion.add(first);
            fusion.add(frame);
            var result = fusion.image();
            assertEquals(1, fusion.adjustedFrames());
            assertEquals(0, fusion.locallyAdjustedFrames());
            assertTrue(error(first, result) < error(first, frame) / 3);
            if (map.scale() > 1) {
                for (int y = 0; y < h; y++) assertEquals(first.getRGB(0, y), result.getRGB(0, y));
            }
        }
        assertEquals(FocusRegistration.Mapping.IDENTITY, registration.estimate(pixels(first)));
    }

    @Test
    void conservativeAlignmentRejectsSmallFitsAndRetainsTranslationAndScale() {
        int w = 513, h = 343;
        var first = target(w, h, 1, 0, 0);
        for (var mode : new FocusFusion[]{FocusFusion.ADAPTIVE_FIXED, FocusFusion.ADAPTIVE_AUTO}) {
            var fusion = mode.accumulator(first);
            fusion.add(first);
            fusion.add(target(w, h, 1, .35, -.65));
            assertEquals(0, fusion.adjustedFrames());
            fusion.add(target(w, h, 1, -3, 0));
            fusion.add(target(w, h, 1.027, 0, 0));
            assertEquals(mode == FocusFusion.ADAPTIVE_AUTO ? 2 : 0, fusion.adjustedFrames());
            assertEquals(0, fusion.locallyAdjustedFrames());
        }
        assertTrue(new FocusRegistration.Mapping(1, 0, 1.5).significant(64, 64));
        assertTrue(new FocusRegistration.Mapping(1.002, 0, 0).significant(6000, 4000));
        assertTrue(!new FocusRegistration.Mapping(1.002, 0, 0).significant(600, 400));
    }

    @Test
    void leavesFeaturelessAndUnrelatedFramesUnwarped() {
        var registration = new FocusRegistration(128, 96);
        var random = new Random(493);
        var first = target(128, 96, 1, 0, 0);
        var flat = image(128, 96, (x, y) -> grey(100));
        var noise = image(128, 96, (x, y) -> random.nextInt());
        registration.estimate(pixels(first));
        assertEquals(FocusRegistration.Mapping.IDENTITY, registration.estimate(pixels(flat)));
        assertEquals(FocusRegistration.Mapping.IDENTITY, registration.estimate(pixels(noise)));
        var blank = new FocusRegistration(128, 96);
        blank.estimate(pixels(flat));
        assertEquals(FocusRegistration.Mapping.IDENTITY, blank.estimate(pixels(first)));
    }

    @Test
    void changesInSmoothIlluminationAloneCannotJustifyAScaleChange() {
        var registration = new FocusRegistration(384, 256);
        for (int offset : new int[]{0, 10, -12}) {
            var shading = image(384, 256, (x, y) ->
                    grey(120 + (int) Math.round(9 * Math.sin((x + offset) * .028) + 10 * Math.cos(y * .025))));
            assertEquals(FocusRegistration.Mapping.IDENTITY, registration.estimate(pixels(shading)));
        }
    }

    @Test
    void distantPeaksRetainOnePlaneAndAnEvenStrongerPlaneCanReplaceIt() {
        var a = image(24, 24, (x, y) -> grey(128 + sign(x) * 70));
        var b = image(24, 24, (x, y) -> grey(128 - sign(x) * 70));
        var c = image(24, 24, (x, y) -> grey(128 - sign(x) * 90));
        var flat = image(24, 24, (x, y) -> grey(128));
        var fusion = FocusFusion.ADAPTIVE.accumulator(a);
        for (var frame : new BufferedImage[]{a, flat, flat, b}) fusion.add(frame);
        assertEquals(a.getRGB(12, 12), fusion.image().getRGB(12, 12));
        for (int i = 0; i < 253; i++) fusion.add(flat);
        fusion.add(b);
        assertEquals(a.getRGB(12, 12), fusion.image().getRGB(12, 12));
        fusion.add(c);
        assertEquals(c.getRGB(12, 12), fusion.image().getRGB(12, 12));
    }

    @Test
    void isolatedDefectCannotWinAndFlatNoiseAveragesDown() {
        var black = image(65, 63, (x, y) -> 0);
        var hot = image(65, 63, (x, y) -> x == 12 && y == 10 ? 0xff0000 : 0);
        var fusion = FocusFusion.ADAPTIVE.accumulator(hot);
        fusion.add(hot);
        for (int i = 1; i < 10; i++) fusion.add(black);
        assertEquals(0xff1a0000, fusion.image().getRGB(12, 10));
        var random = new Random(493);
        var flat = image(65, 63, (x, y) -> grey(128));
        var noisy = FocusFusion.ADAPTIVE.accumulator(flat);
        for (int i = 0; i < 32; i++) {
            noisy.add(image(65, 63, (x, y) -> grey(128 + random.nextInt(-8, 9))));
        }
        assertTrue(error(flat, noisy.image()) < 2);
    }

    @Test
    void suppressesNoisePeaksButKeepsARealLinePatternOnOnePlane() {
        int width = 95, height = 75;
        var random = new Random(493);
        var flat = image(width, height, (x, y) -> grey(128));
        var fusion = FocusFusion.ADAPTIVE.accumulator(flat);
        for (int i = 0; i < 32; i++) {
            boolean sharp = i == 16;
            fusion.add(image(width, height, (x, y) -> grey(128 + random.nextInt(-12, 13)
                    + (sharp && x >= 60 ? 32 * sign(x) : 0))));
        }
        var result = fusion.image();
        double squared = 0, contrast = 0;
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < 48; x++) {
                int delta = (result.getRGB(x, y) & 255) - 128;
                squared += delta * delta;
            }
            for (int x = 68; x < 92; x++) contrast += sign(x) * (result.getRGB(x, y) & 255);
        }
        assertTrue(Math.sqrt(squared / (48 * height)) < 1.8);
        assertTrue(contrast / (24 * height) > 28);
    }

    @Test
    void parallelBandsArePixelIdenticalThroughShiftsAndChangingOverlap() {
        var ref = target(347, 513, 1, 0, 0);
        try (var pool = Executors.newFixedThreadPool(3)) {
            var serial = FocusFusion.ADAPTIVE.accumulator(ref);
            var parallel = FocusFusion.ADAPTIVE.accumulator(ref, pool, 4);
            for (var image : new BufferedImage[]{ref, target(347, 513, 1.027, 3.35, -2.62),
                    target(347, 513, .958, -2.65, 2.25), ref}) {
                serial.add(image);
                parallel.add(image);
                assertArrayEquals(pixels(serial.image()), pixels(parallel.image()));
            }
            assertTrue(parallel.adjustedFrames() > 0);
            assertEquals(serial.adjustedFrames(), parallel.adjustedFrames());
        }
    }

    @Test
    void handlesClippedWindowsRasterOffsetsAndReusedInputs() {
        var random = new Random(495);
        for (int w : new int[]{1, 2, 5, 23, 96}) {
            for (int h : new int[]{1, 3, 11, 51}) {
                var parent = image(w + 9, h + 8, (x, y) -> random.nextInt());
                var first = parent.getSubimage(4, 5, w, h);
                var bgr = new BufferedImage(w, h, BufferedImage.TYPE_3BYTE_BGR);
                int[] expected = pixels(first);
                bgr.setRGB(0, 0, w, h, expected, 0, w);
                var fusion = FocusFusion.ADAPTIVE.accumulator(first);
                fusion.add(first);
                first.setRGB(0, 0, ~expected[0]);
                fusion.add(bgr);
                assertArrayEquals(expected, pixels(fusion.image()));
                assertThrows(IllegalArgumentException.class, () -> fusion.add(parent));
            }
        }
    }

    @Test
    void borrowingRgbStorageDoesNotRetainAFrameOrBypassColourConversion() {
        int w = 137, h = 261;
        var random = new Random(493);
        var packed = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        var linearModel = new DirectColorModel(ColorSpace.getInstance(ColorSpace.CS_LINEAR_RGB),
                24, 0xff0000, 0xff00, 0xff, 0, false, java.awt.image.DataBuffer.TYPE_INT);
        var linear = new BufferedImage(linearModel, linearModel.createCompatibleWritableRaster(w, h), false, null);
        var reference = FocusFusion.ADAPTIVE.accumulator(packed);
        try (var pool = Executors.newSingleThreadExecutor()) {
            var parallel = FocusFusion.ADAPTIVE.accumulator(packed, pool, 2);
            for (var frame : new BufferedImage[]{packed, packed, linear, packed, linear}) {
                int[] rgb = random.ints(w * h).toArray();
                frame.setRGB(0, 0, w, h, rgb, 0, w);
                var copy = new BufferedImage(w, h, BufferedImage.TYPE_3BYTE_BGR);
                copy.setRGB(0, 0, w, h, pixels(frame), 0, w);
                reference.add(copy);
                parallel.add(frame);
                frame.setRGB(0, 0, w, h, new int[w * h], 0, w);
                assertArrayEquals(pixels(reference.image()), pixels(parallel.image()));
            }
        }
    }

    @Test
    void fullWindowsEdgesAndDistantPeaksMatchScalarAccumulationExactly() {
        var random = new Random(498);
        for (int w : new int[]{9, 17, 18, 25, 26, 43, 139}) {
            int h = 131;
            var first = target(w, h, 1, 0, 0);
            var expected = new AdaptiveFocusFusion(first, Runnable::run, 1, new FocusGradients());
            var actual = new AdaptiveFocusFusion(first, Runnable::run, 3);
            var flat = image(w, h, (x, y) -> grey(100));
            for (var frame : new BufferedImage[]{first, target(w, h, 1.03, 1.1, -2.4), flat, flat,
                    image(w, h, (x, y) -> random.nextInt()), flat, flat, flat, first,
                    image(w, h, (x, y) -> grey(x % 2 == 0 ? 255 : 0))}) {
                expected.add(frame);
                actual.add(frame);
                assertArrayEquals(expected.peak, actual.peak);
                assertArrayEquals(expected.peakAge, actual.peakAge);
                assertArrayEquals(expected.weights, actual.weights);
                assertArrayEquals(expected.red, actual.red);
                assertArrayEquals(expected.green, actual.green);
                assertArrayEquals(expected.blue, actual.blue);
            }
            assertArrayEquals(pixels(expected.image()), pixels(actual.image()));
        }
    }

    @Test
    void finishOnlyOverwritesAnOwnedDenseRgbDestination() {
        var first = target(43, 29, 1, 0, 0);
        var fusion = FocusFusion.ADAPTIVE.accumulator(first);
        fusion.add(first);
        var parent = image(50, 37, (x, y) -> grey(13));
        var view = parent.getSubimage(2, 4, 43, 29);
        var before = pixels(parent);
        assertNotSame(view, fusion.finish(view));
        assertArrayEquals(before, pixels(parent));
        var bgr = new BufferedImage(43, 29, BufferedImage.TYPE_3BYTE_BGR);
        assertNotSame(bgr, fusion.finish(bgr));
        var transposed = image(29, 43, (x, y) -> 0);
        assertNotSame(transposed, fusion.finish(transposed));
        var destination = image(43, 29, (x, y) -> 0);
        assertSame(destination, fusion.finish(destination));
        assertArrayEquals(pixels(first), pixels(destination));
    }

    private static BufferedImage target(int width, int height, double scale, double dx, double dy) {
        return image(width, height, (x, y) -> {
            double u = (x - dx - (width - 1) * 0.5) / scale;
            double v = (y - dy - (height - 1) * 0.5) / scale;
            return grey((int) Math.round(125 + 36 * Math.cos(.22 * u + .07 * v) + 32 * Math.sin(.29 * v - .09 * u)
                    + 25 * Math.cos(.24 * v - .16 * u) + 15 * Math.cos(.41 * u + .6 * v) + 11 * Math.sin(u * .013 * v)));
        });
    }

    private static BufferedImage image(int width, int height, IntBinaryOperator rgb) {
        var result = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) result.setRGB(x, y, rgb.applyAsInt(x, y));
        }
        return result;
    }

    private static int[] pixels(BufferedImage image) {
        int w = image.getWidth();
        return image.getRGB(0, 0, w, image.getHeight(), null, 0, w);
    }

    private static int sign(int i) {
        return i % 2 == 0 ? 1 : -1;
    }

    private static int grey(int i) {
        return i * 0x010101;
    }

    private static BufferedImage merge(FocusFusion method, BufferedImage a, BufferedImage b) {
        var fusion = method.accumulator(a);
        fusion.add(a);
        fusion.add(b);
        return fusion.image();
    }

    private static double error(BufferedImage a, BufferedImage b) {
        long sum = 0;
        for (int y = 0; y < a.getHeight(); y++) {
            for (int x = 0; x < a.getWidth(); x++) sum += Math.abs((a.getRGB(x, y) & 255) - (b.getRGB(x, y) & 255));
        }
        return (double) sum / (a.getWidth() * a.getHeight());
    }
}
