package com.photographer.focusstack.analysis.service;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class DepthMetricsTest {
    @Test
    void boundaryMetricIgnoresLabelOrderButPenalizesExtraEdgesAndMissingEdges() {
        int width = 64, height = 32;
        var depth = new float[width * height];
        var reversed = new float[depth.length];
        var noise = new float[depth.length];
        var constant = new float[depth.length];
        for (int y = 0; y < height; y++) for (int x = 0; x < width; x++) {
            int p = y * width + x;
            depth[p] = x < 32 ? 1 : 2;
            reversed[p] = x < 32 ? 9 : 3;
            noise[p] = 1 + x % 2;
            constant[p] = 1;
        }
        var exact = DepthMetrics.edgeScores(depth, reversed, width, height, 3);
        assertEquals(1, exact.precision());
        assertEquals(1, exact.recall());
        assertEquals(1, exact.f1());
        var noisy = DepthMetrics.edgeScores(depth, noise, width, height, 3);
        assertEquals(1, noisy.recall());
        assertTrue(noisy.precision() < .2);
        assertTrue(noisy.f1() < .4);
        assertEquals(0, DepthMetrics.edgeScores(depth, constant, width, height, 3).f1());
        Arrays.fill(depth, 1);
        assertTrue(Double.isNaN(DepthMetrics.edgeScores(depth, noise, width, height, 3).f1()));
    }

    @Test
    void invalidDepthNeverBecomesAZeroDepthEdge() {
        float[] depth = {Float.NaN, 0, Float.POSITIVE_INFINITY, .09f, 1, 1, 4.1f};
        for (boolean value : DepthMetrics.boundaryBand(depth, depth.length, 1, 1)) assertFalse(value);
        assertTrue(DepthMetrics.validDepth(.1f));
        assertTrue(DepthMetrics.validDepth(4f));
        assertFalse(DepthMetrics.validDepth(-1));
    }

    @Test
    void bandCoversBothSidesButOnlyFiniteReferencePixels() {
        float[] depth = {1, 1, 1, 2, 2, Float.NaN, 2, 2};
        assertArrayEquals(new boolean[] {false, true, true, true, true, false, false, false},
                DepthMetrics.boundaryBand(depth, 8, 1, 1));
    }

    @Test
    void metricsAbstainWhenThereIsNoValidSupport() {
        assertTrue(Double.isNaN(DepthMetrics.maskedMae(new float[] {1}, new float[] {2}, new boolean[] {false})));
        assertTrue(Double.isNaN(DepthMetrics.maskedMae(new float[] {Float.NaN}, new float[] {2}, new boolean[] {true})));
        assertEquals(2, DepthMetrics.maskedMae(new float[] {4, 9}, new float[] {2, 1}, new boolean[] {true, false}));
        assertThrows(IllegalArgumentException.class,
                () -> DepthMetrics.maskedMae(new float[1], new float[2], new boolean[1]));
    }

    @Test
    void envelopeMeasureReportsOnlyExcursions() {
        assertEquals(0, DepthMetrics.envelopeExcess(42, 20, 50));
        assertEquals(5, DepthMetrics.envelopeExcess(15, 20, 50));
        assertEquals(7, DepthMetrics.envelopeExcess(57, 20, 50));
    }

    @Test
    void sobelProxyIsInvariantToOffsetAndScalesWithContrast() {
        var a = new float[25];
        var b = new float[25];
        for (int y = 0; y < 5; y++) for (int x = 0; x < 5; x++) {
            a[5 * y + x] = 3 * x + 7 * y;
            b[5 * y + x] = 10 + 2 * a[5 * y + x];
        }
        assertEquals(2 * DepthMetrics.tenengrad(a, 5, 0, 0, 5, 5),
                DepthMetrics.tenengrad(b, 5, 0, 0, 5, 5), 1e-8);
        Arrays.fill(a, 27);
        assertEquals(0, DepthMetrics.tenengrad(a, 5, 0, 0, 5, 5));
    }
}
