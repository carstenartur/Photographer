package com.photographer.focusstack.analysis.service;

import java.util.Random;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

class FocusGradientsTest {
    @Test
    void gradientsMatchTheScalarRuleOnClippedRowsAndPartialVectors() {
        var kernel = FocusGradients.INSTANCE;
        if (Runtime.version().feature() == 25 && ModuleLayer.boot().findModule("jdk.incubator.vector").isPresent()) {
            assertEquals("FocusGradientVectors", kernel.getClass().getSimpleName());
        }
        var random = new Random(493);
        for (int length = 1; length <= 131; length++) {
            int left = length % 7, right = left + length - 1;
            int[] a = random.ints(right + 4).toArray();
            int[] b = random.ints(a.length).toArray();
            int[] fine = new int[a.length], wide = new int[a.length], vertical = new int[a.length];
            kernel.horizontal(a, fine, wide, left, right);
            kernel.fill(a, b, vertical, left, right + 1, 0, 0);
            int[] expectedFine = new int[a.length], expectedWide = new int[a.length], expectedVertical = new int[a.length];
            for (int x = left; x <= right; x++) {
                expectedVertical[x] = FocusGradients.contrast(a[x], b[x]);
                if (x == right) break;
                expectedFine[x] = FocusGradients.contrast(a[x], a[x + 1]);
                expectedWide[x] = FocusGradients.contrast(a[Math.max(left, x - 1)], a[Math.min(right, x + 2)]);
            }
            assertArrayEquals(expectedFine, fine);
            assertArrayEquals(expectedWide, wide);
            assertArrayEquals(expectedVertical, vertical);
        }
    }
}
