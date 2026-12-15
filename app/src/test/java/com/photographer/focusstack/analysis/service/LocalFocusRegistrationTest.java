package com.photographer.focusstack.analysis.service;

import java.awt.image.BufferedImage;
import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.Executors;
import java.util.function.IntBinaryOperator;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LocalFocusRegistrationTest {
    private static final int WIDTH = 389, HEIGHT = 257;
    private static final int[] BLANK = new int[WIDTH * HEIGHT];

    @Test
    void laterDetailsWithOppositeShiftsAlignToTheirOwnFirstClearAppearance() {
        var registration = new FocusRegistration(WIDTH, HEIGHT);
        registration.estimate(BLANK);
        int[] first = patches(0, 0);
        registration.estimate(first);
        assertFalse(registration.locallyAdjusted());
        for (int shift : new int[]{6, -8, 4, 6}) {
            int[] moved = patches(shift, 2);
            assertEquals(FocusRegistration.Mapping.IDENTITY, registration.estimate(moved));
            assertTrue(registration.locallyAdjusted());
            int[] aligned = corrected(registration, moved);
            for (int x : new int[]{64, 320}) {
                assertTrue(error(first, aligned, x) < 0.45 * error(first, moved, x));
            }
            for (int y = 0; y < HEIGHT; y++) {
                for (int x = 0; x < WIDTH; x++) {
                    if (x == 0 || x >= 384 || y == 0 || y == HEIGHT - 1 || (x >= 128 && x < 256)) {
                        assertEquals(moved[y * WIDTH + x], aligned[y * WIDTH + x]);
                    }
                }
            }
        }
        registration.estimate(first);
        assertFalse(registration.locallyAdjusted());
        assertArrayEquals(first, corrected(registration, first));
    }

    @Test
    void ignoresAmbiguousMissingAndUnrelatedEvidence() {
        var registration = new FocusRegistration(WIDTH, HEIGHT);
        registration.estimate(BLANK);
        var random = new Random(493);
        for (int[] frame : new int[][]{
                pixels((x, y) -> (x / 8 % 2) * 255),
                pixels((x, y) -> ((x + 4) / 8 % 2) * 255),
                BLANK, pixels((x, y) -> random.nextInt(256)), pixels((x, y) -> random.nextInt(256))}) {
            registration.estimate(frame);
            assertFalse(registration.locallyAdjusted());
        }
    }

    @Test
    void neverExtrapolatesAPeakAtTheSearchBoundary() {
        var registration = new FocusRegistration(WIDTH, HEIGHT);
        registration.estimate(BLANK);
        registration.estimate(patches(0, 0));
        registration.estimate(patches(12, 0));
        assertFalse(registration.locallyAdjusted());
    }

    @Test
    void bandsUseTheSameCorrectionAndCountEachFrameOnlyOnce() {
        var image = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var serial = FocusFusion.ADAPTIVE.accumulator(image);
            var parallel = FocusFusion.ADAPTIVE.accumulator(image, pool, 2);
            for (int[] frame : new int[][]{BLANK, patches(0, 0), patches(6, -2), BLANK}) {
                image.setRGB(0, 0, WIDTH, HEIGHT, frame, 0, WIDTH);
                serial.add(image);
                parallel.add(image);
            }
            assertEquals(1, parallel.adjustedFrames());
            assertEquals(1, parallel.locallyAdjustedFrames());
            assertArrayEquals(serial.image().getRGB(0, 0, WIDTH, HEIGHT, null, 0, WIDTH),
                    parallel.image().getRGB(0, 0, WIDTH, HEIGHT, null, 0, WIDTH));
        }
    }

    private static int[] patches(int dx, int dy) {
        return pixels((x, y) -> {
            int u = x < WIDTH / 2 ? x - 64 - dx : x - 320 + dx;
            int v = y - 128 - dy;
            if (Math.abs(u) > 24 || Math.abs(v) > 24) return 120;
            return (int) (125 + 36 * Math.sin(.29 * u + .07 * v) + 32 * Math.cos(.27 * v - .11 * u)
                    + 25 * Math.sin(.24 * v - .16 * u) + 20 * Math.cos(.41 * u + .37 * v));
        });
    }

    private static int[] pixels(IntBinaryOperator luma) {
        int[] frame = new int[WIDTH * HEIGHT];
        Arrays.setAll(frame, i -> luma.applyAsInt(i % WIDTH, i / WIDTH) * 0x010101);
        return frame;
    }

    private static int[] corrected(FocusRegistration registration, int[] frame) {
        int[] result = new int[frame.length];
        int[] row = new int[WIDTH];
        for (int y = 0; y < HEIGHT; y++) {
            System.arraycopy(frame, y * WIDTH, row, 0, WIDTH);
            registration.correctRow(frame, row, y);
            System.arraycopy(row, 0, result, y * WIDTH, WIDTH);
        }
        return result;
    }

    private static int error(int[] reference, int[] sample, int centre) {
        int sum = 0;
        for (int y = 116; y < 140; y++) {
            for (int x = centre - 12; x < centre + 12; x++) {
                int i = y * WIDTH + x;
                sum += Math.abs((reference[i] & 255) - (sample[i] & 255));
            }
        }
        return sum;
    }
}
