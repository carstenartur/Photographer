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

    @Test
    void useLaterAlignedEvidenceWithoutErasingARealNeighbour() {
        int[] flat = grey(100, 100, 100, 100, 100);
        int[] sharp = grey(100, 100, 100, 150, 200);
        int[] ghost = grey(100, 130, 100, 150, 200);
        byte[] source = new byte[5];
        DoubleContours.keepSharpRuns(source, 0, flat, 0, 4);
        DoubleContours.keepSharpRuns(source, 0, sharp, 0, 4);
        DoubleContours.keepSharpRuns(source, 0, flat, 0, 4);
        int[] result = ghost.clone();
        assertEquals(1, DoubleContours.correct(flat, source, result, 5, 1));
        assertArrayEquals(sharp, result);
        assertEquals(0, DoubleContours.correct(flat, source, result, 5, 1));
        assertEquals(0, DoubleContours.correct(flat, source, grey(100, 130, 100, 100, 200), 5, 1));
        DoubleContours.keepSharpRuns(source, 0, ghost, 0, 4);
        assertEquals(0, DoubleContours.correct(flat, source, ghost.clone(), 5, 1));
    }

    private static int[] grey(int... levels) {
        return java.util.Arrays.stream(levels).map(value -> value * 0x10101).toArray();
    }
}
