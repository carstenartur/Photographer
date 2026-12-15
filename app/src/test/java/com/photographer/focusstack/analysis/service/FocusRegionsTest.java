package com.photographer.focusstack.analysis.service;

import com.photographer.focusstack.analysis.service.FocusRegions.Status;
import java.awt.image.BufferedImage;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class FocusRegionsTest {
    private final FocusRegions regions = new FocusRegions(2, 1, List.of(1, 0, 0));

    @Test
    void matchesThePilotWithOddDimensionsAndRandomTies() {
        var random = new Random(493);
        var image = new BufferedImage(35, 18, BufferedImage.TYPE_INT_RGB);
        for (int i = 0; i < 10; i++) {
            for (int y = 0; y < 18; y++) {
                for (int x = 0; x < 35; x++) image.setRGB(x, y, random.nextInt());
            }
            var scores = regions.measure(image);
            for (int tile = 0; tile < 2; tile++) {
                var box = new FocusStudy.Box(17 * tile, 0, 17 + tile, 18);
                assertEquals(FocusMeasures.SML.score(FocusMeasures.luma(image, box)), scores[tile], 1e-10);
            }
        }
        for (int trial = 0; trial < 100; trial++) {
            double[][] rows = new double[10][2];
            for (double[] row : rows) Arrays.setAll(row, i -> random.nextInt(14));
            var pilot = FocusDecisions.curves(rows, FocusDecisions.Sampling.EVERY);
            var result = regions.select(rows);
            if (pilot.selected().isEmpty()) {
                assertEquals(Status.UNRESOLVED, result.status());
                assertEquals(FocusDecisions.all(10), result.indices());
            } else assertEquals(pilot.selected(), result.indices());
        }
    }

    @Test
    void retainsEverythingIfEvenOneTileIsFlatOrStartsAtItsPeak() {
        for (int first : new int[]{3, 10}) {
            var decision = regions.select(new double[][]{{1, first}, {15, 3}, {2, 3}});
            assertEquals(Status.UNRESOLVED, decision.status());
            assertEquals(List.of(0, 1, 2), decision.indices());
        }
        assertEquals(List.of(1, 2), regions.select(new double[][]{{1, 1}, {15, 2}, {2, 13}}).indices());
        var hundred = new double[100][2];
        hundred[94][0] = 15;
        hundred[99][1] = 13;
        assertEquals(List.of(94, 99), regions.select(hundred).indices());
    }

    @Test
    void validatesAndNormalisesTheCacheKey() {
        assertNull(FocusRegions.parse(null));
        assertEquals(regions, FocusRegions.parse(List.of(2, 1, 0, 1)));
        for (var grid : List.of(List.of(2, 1), List.of(1, 0, 0), List.of(2, 1, 2),
                List.of(64, 65, 0), List.of(2, 1, -1), Arrays.asList(2, 1, null))) {
            assertThrows(IllegalArgumentException.class, () -> FocusRegions.parse(grid));
        }
        var small = new BufferedImage(15, 12, BufferedImage.TYPE_INT_RGB);
        assertThrows(IllegalArgumentException.class, () -> regions.measure(small));
    }
}
