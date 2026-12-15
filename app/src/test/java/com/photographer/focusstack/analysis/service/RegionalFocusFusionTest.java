package com.photographer.focusstack.analysis.service;

import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RegionalFocusFusionTest {

    @Test
    void packedSrgbSubimagesMatchTheConvertedRasterPath() {
        var random = new Random(495);
        var packed = new BufferedImage(34, 28, BufferedImage.TYPE_INT_RGB).getSubimage(5, 6, 21, 17);
        var bgr = new BufferedImage(21, 17, BufferedImage.TYPE_3BYTE_BGR);
        var direct = new RegionalFocusFusion(packed);
        var converted = new RegionalFocusFusion(bgr);
        for (int i = 0; i < 5; i++) {
            for (int y = 0; y < 17; y++) {
                for (int x = 0; x < 21; x++) {
                    int colour = random.nextInt();
                    packed.setRGB(x, y, colour);
                    bgr.setRGB(x, y, colour);
                }
            }
            direct.add(packed);
            converted.add(bgr);
        }
        assertArrayEquals(converted.image().getRGB(0, 0, 21, 17, null, 0, 21),
                direct.image().getRGB(0, 0, 21, 17, null, 0, 21));
    }

    @Test
    void preservesColourAcrossRingWrapAndClippedBorders() {
        var random = new Random(493);
        for (int width : new int[]{1, 2, 6, 19}) {
            for (int height : new int[]{1, 2, 4, 5, 23}) {
                var image = new BufferedImage(width, height, BufferedImage.TYPE_3BYTE_BGR);
                for (int y = 0; y < height; y++) {
                    for (int x = 0; x < width; x++) {
                        image.setRGB(x, y, random.nextInt());
                    }
                }
                var fusion = new RegionalFocusFusion(image);
                fusion.add(image);
                fusion.add(image);
                var result = fusion.image();
                for (int y = 0; y < height; y++) {
                    for (int x = 0; x < width; x++) {
                        assertEquals(image.getRGB(x, y), result.getRGB(x, y));
                    }
                }
            }
        }
        var image = new BufferedImage(4, 5, BufferedImage.TYPE_INT_RGB);
        var fusion = new RegionalFocusFusion(image);
        assertThrows(IllegalArgumentException.class,
                () -> fusion.add(new BufferedImage(5, 4, BufferedImage.TYPE_INT_RGB)));
    }

    @Test
    void resolvesFineAndWideLinesAtDifferentDepthsInEitherOrder() {
        var near = new BufferedImage(48, 32, BufferedImage.TYPE_INT_RGB);
        var far = new BufferedImage(48, 32, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 32; y++) {
            for (int x = 0; x < 48; x++) {
                near.setRGB(x, y, x < 24 ? (x % 2 == 0 ? 0xffffff : 0) : 0x808080);
                far.setRGB(x, y, x >= 24 ? (y / 3 % 2 == 0 ? 0 : 0xffffff) : 0x808080);
            }
        }
        for (var first : new BufferedImage[]{near, far}) {
            var fusion = new RegionalFocusFusion(first);
            fusion.add(first);
            fusion.add(first == near ? far : near);
            var result = fusion.image();
            for (int y = 0; y < 32; y++) {
                for (int x = 0; x < 48; x++) {
                    if (x < 16 || x >= 32) {
                        assertEquals((x < 24 ? near : far).getRGB(x, y), result.getRGB(x, y));
                    }
                }
            }
        }
    }

    @Test
    void isolatedHotPixelDoesNotWinAgainstFlatBackground() {
        var black = new BufferedImage(25, 21, BufferedImage.TYPE_INT_RGB);
        var defect = new BufferedImage(25, 21, BufferedImage.TYPE_INT_RGB);
        defect.setRGB(12, 10, 0xff0000);
        defect.setRGB(0, 0, 0x0000ff);
        var fusion = new RegionalFocusFusion(defect);
        fusion.add(defect);
        for (int i = 1; i < 10; i++) {
            fusion.add(black);
        }
        var result = fusion.image();
        assertEquals(0xff1a0000, result.getRGB(12, 10));
        assertEquals(0xff00001a, result.getRGB(0, 0));
        assertEquals(0xff000000, result.getRGB(11, 10));
    }

    @Test
    void reducesErrorAgainstKnownUniformGreyComparedWithPixelSelection() {
        var random = new Random(493);
        var frame = new BufferedImage(64, 64, BufferedImage.TYPE_INT_RGB);
        var pixel = FocusFusion.PIXEL.accumulator(frame);
        var regional = FocusFusion.REGIONAL.accumulator(frame);
        for (int i = 0; i < 32; i++) {
            for (int y = 0; y < 64; y++) {
                for (int x = 0; x < 64; x++) {
                    frame.setRGB(x, y, (128 + random.nextInt(-8, 9)) * 0x010101);
                }
            }
            pixel.add(frame);
            regional.add(frame);
        }
        double error = meanAbsoluteError(regional.image());
        assertTrue(error < 2);
        assertTrue(error < meanAbsoluteError(pixel.image()) / 3);
    }

    private static double meanAbsoluteError(BufferedImage image) {
        long error = 0;
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                error += Math.abs((image.getRGB(x, y) & 255) - 128);
            }
        }
        return (double) error / (image.getWidth() * image.getHeight());
    }
}
