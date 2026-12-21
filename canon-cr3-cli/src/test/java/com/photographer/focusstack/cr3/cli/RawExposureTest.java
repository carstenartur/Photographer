package com.photographer.focusstack.cr3.cli;

import com.photographer.focusstack.cr3.processing.BlackLevel;
import com.photographer.focusstack.cr3.raw.Cr3RawImage;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RawExposureTest {
    @Test
    void givesBoundedTrialsAndDoesNotMeterDarkFrames() {
        for (var pattern : Cr3RawImage.BayerPattern.values()) {
            int[] values = {0, 0, 0, 0};
            var image = new Cr3RawImage(2, 2, values, 10, pattern);
            var black = BlackLevel.global(0);
            assertTrue(RawExposure.nextTrial(RawExposure.measure(image, black, 0, 0)).contains("low signal"));
            java.util.Arrays.fill(values, 200);
            assertTrue(RawExposure.nextTrial(RawExposure.measure(image, black, 0, 0)).contains("+1.00 EV"));
            values[pattern.name().indexOf('R')] = 1023;
            var channels = RawExposure.measure(image, black, 0, 0);
            assertEquals(1, channels[0].clipped);
            assertTrue(RawExposure.nextTrial(channels).contains("-1 EV"));
        }
    }

    @Test
    void appliesBlackBeforePercentilesAndKeepsGreensSeparate() {
        var image = new Cr3RawImage(2, 2, new int[]{1023, 100, 562, 99}, 10, Cr3RawImage.BayerPattern.RGGB);
        var result = RawExposure.measure(image, BlackLevel.global(100), 0, 0);
        assertEquals(1, result[0].clipped);
        assertEquals(1, result[1].dark);
        assertEquals(0.5, result[2].quantile(.999), .001);
        assertEquals(1, result[3].dark);
        assertEquals(1, RawExposure.measure(image, BlackLevel.global(100), 1, 1)[3].clipped);
    }
}
