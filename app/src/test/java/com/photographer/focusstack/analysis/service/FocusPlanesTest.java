package com.photographer.focusstack.analysis.service;

import com.photographer.focusstack.analysis.service.SeriesProcessor.Mode;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import static org.junit.jupiter.api.Assertions.*;

class FocusPlanesTest {
    private static BufferedImage target(int left) {
        var image = new BufferedImage(59, 37, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 37; y++) {
            for (int x = left; x < left + 24; x++) {
                if (x % 2 == 0) image.setRGB(x, y, 0xffffff);
            }
        }
        return image;
    }

    @Test
    void recoverTwoPlanesAndLeaveFlatOrTiedCellsUnknown() {
        var planes = new FocusPlanes(59, 37);
        planes.add(target(0));
        planes.add(target(24));
        var depth = planes.render(Mode.DEPTH, 1);
        assertEquals(1, depth.getRGB(6, 6) & 255);
        assertEquals(255, depth.getRGB(30, 6) & 255);
        assertEquals(0, depth.getRGB(58, 36) & 255);
        assertEquals(255, planes.render(Mode.CONFIDENCE, 1).getRGB(6, 6) & 255);
        var near = planes.render(Mode.REFOCUS, 1);
        var far = planes.render(Mode.REFOCUS, 2);
        assertEquals(255, near.getRGB(6, 6) & 255);
        assertTrue((near.getRGB(30, 6) & 255) < 180);
        assertTrue((far.getRGB(6, 6) & 255) < 180);
        assertEquals(255, far.getRGB(30, 6) & 255);
        assertThrows(IllegalArgumentException.class, () -> planes.render(Mode.REFOCUS, 3));
        planes.add(target(0));
        assertEquals(0, planes.render(Mode.DEPTH, 1).getRGB(6, 6) & 255);
    }
}
