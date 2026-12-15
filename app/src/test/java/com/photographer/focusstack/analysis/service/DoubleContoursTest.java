package com.photographer.focusstack.analysis.service;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DoubleContoursTest {
    @Test
    void restoreOnlySupportedPlateausInEitherDirection() {
        int[] base = {0, 0xffffff, 0xffffff, 0xffffff, 0xffffff, 0xffffff, 0xffffff};
        int[] ghost = {0, 0x777777, 0x777777, 0x777777, 0xffffff, 0xffffff, 0xffffff};
        int[] shifted = {0, 0, 0, 0, 0xffffff, 0xffffff, 0xffffff};
        assertEquals(0, DoubleContours.correct(base, base.clone(), 7, 1));
        assertEquals(0, DoubleContours.correct(base, shifted, 7, 1));
        assertEquals(0, DoubleContours.correct(ghost, ghost.clone(), 7, 1));
        for (int w : new int[]{1, 7}) {
            int[] corrected = ghost.clone();
            assertEquals(3, DoubleContours.correct(base, corrected, w, 7 / w));
            assertArrayEquals(base, corrected);
        }
    }
}
