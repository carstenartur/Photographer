package com.photographer.focusstack.analysis.service;

import org.junit.jupiter.api.Test;
import java.awt.Transparency;
import java.awt.color.ColorSpace;
import java.awt.image.BufferedImage;
import java.awt.image.ComponentColorModel;
import java.awt.image.DataBuffer;
import java.util.Random;
import static org.junit.jupiter.api.Assertions.*;

class BurstAverageTest {
    private static int signal(int x, int y) {
        return 20000 + ((x * 173 + y * 711 + x * y * 17) % 12000);
    }

    private static BufferedImage frame(int shift, int seed) {
        var cm = new ComponentColorModel(ColorSpace.getInstance(ColorSpace.CS_sRGB),
                false, false, Transparency.OPAQUE, DataBuffer.TYPE_USHORT);
        var raster = cm.createCompatibleWritableRaster(64, 64);
        var random = new Random(seed);
        for (int y = 0; y < 64; y++) {
            for (int x = 0; x < 64; x++) {
                int value = signal(x - shift, y) + random.nextInt(-500, 501);
                if (shift != 0 && x - shift == 27 && y == 30) value = 60000;
                for (int c = 0; c < 3; c++) raster.setSample(x, y, c, value);
            }
        }
        return new BufferedImage(cm, raster, false, null);
    }

    @Test
    void reducesNoiseAfterTranslationWithoutCopyingAMovingPoint() {
        var first = frame(0, 0);
        var burst = new BurstAverage(first);
        for (int i = 1; i < 6; i++) burst.add(frame(i % 2 == 0 ? 2 : -1, i));
        var result = burst.finish().getRaster();
        assertEquals(16, result.getSampleModel().getSampleSize(0));
        assertEquals(first.getRaster().getSample(27, 30, 0), result.getSample(27, 30, 0));
        long before = 0, after = 0;
        for (int y = 0; y < 64; y++) {
            for (int x = 0; x < 64; x++) {
                before += Math.abs(first.getRaster().getSample(x, y, 0) - signal(x, y));
                after += Math.abs(result.getSample(x, y, 0) - signal(x, y));
            }
        }
        assertTrue(after * 2 < before);
        assertThrows(IllegalArgumentException.class, () -> burst.add(new BufferedImage(64, 64, BufferedImage.TYPE_INT_RGB)));
    }
}
