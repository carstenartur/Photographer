package com.photographer.focusstack.camera.recipes;

import com.photographer.focusstack.analysis.service.PortraitProcessor.Probe;
import com.photographer.focusstack.analysis.service.PortraitProcessor.Sample;
import com.photographer.focusstack.camera.recipes.PortraitPlanner.Limits;
import com.photographer.focusstack.camera.recipes.PortraitSequence.Grid;
import com.photographer.focusstack.camera.recipes.PortraitSequence.Timing;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Random;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class PortraitPlannerTest {
    private static final Grid GRID = new Grid(3, 1, List.of(0., 1.), 10);

    static Probe probe(Sample nose, Sample neck) {
        var areas = new HashMap<String, Sample>();
        for (String area : PortraitPlanner.AREAS) areas.put(area, new Sample(7, true, true));
        areas.put("NOSE", nose);
        areas.put("NECK", neck);
        return new Probe(areas, 120, 400, 200, 125);
    }
    static final Sample BOTH = new Sample(10, true, true);
    static final Sample SOFT = new Sample(1, true, true);
    static final Sample SHORT = new Sample(10, false, true);
    static final Sample LONG = new Sample(10, true, false);

    static List<Probe> bracket() {
        return List.of(probe(SHORT, SOFT), probe(LONG, SOFT), probe(SOFT, SOFT),
                probe(SOFT, SOFT), probe(SOFT, SHORT), probe(SOFT, LONG));
    }

    private static PortraitPlanner planner(List<Probe> probes, int maxFrames, long millis) {
        var times = IntStream.range(0, 6).mapToObj(i ->
                new Timing(i, i / 2, i % 2 == 0 ? 1 : 0, i % 2 == 0 ? 50 : 0, 10, 100, i * 250L, true, null)).toList();
        return new PortraitPlanner(GRID, probes, times, new Limits(millis, maxFrames));
    }

    @Test
    void requiresBothSharpExposuresAtEachEndAndChargesSkippedTravel() {
        var plan = planner(bracket(), 4, 470);
        assertTrue(plan.select());
        assertEquals(List.of(0, 1, 4, 5), plan.selected().stream().map(PortraitPlanner.Shot::index).toList());
        // 120 + 230 + 120. The lens still traverses position 1.
        assertFalse(planner(bracket(), 4, 469).select());
        assertFalse(planner(bracket(), 3, 2000).select());
    }

    @Test
    void brightButUnfocusedHairCannotFillMissingShadowEvidence() {
        var probes = new java.util.ArrayList<>(bracket());
        var areas = new HashMap<>(probes.getFirst().areas());
        areas.put("HAIR", new Sample(20, false, true));
        probes.set(0, new Probe(areas, 120, 400, 200, 125));
        assertFalse(planner(probes, 6, 5000).select());
    }

    @Test
    void prefersShorterWindowAmongEqualSizeSolutionsAndStillRequiresDifferentEvAndPositions() {
        var plan = planner(List.of(probe(BOTH, BOTH), probe(BOTH, BOTH), probe(BOTH, BOTH),
                probe(BOTH, BOTH), probe(BOTH, BOTH), probe(BOTH, BOTH)), 6, 1000);
        assertTrue(plan.select());
        var shots = plan.selected();
        assertEquals(2, shots.size());
        assertEquals(1, shots.getLast().position() - shots.getFirst().position());
        assertNotEquals(shots.getFirst().evOffset(), shots.getLast().evOffset());
    }

    @Test
    void smallBracketsAgreeWithEnumerationIncludingUnreachableAndBudgetCases() {
        var rng = new Random(8401);
        for (int trial = 0; trial < 80; trial++) {
            var samples = List.of(BOTH, SHORT, LONG, SOFT);
            var probes = IntStream.range(0, 6).mapToObj(i ->
                    probe(samples.get(rng.nextInt(4)), samples.get(rng.nextInt(4)))).toList();
            int budget = rng.nextInt(180, 900);
            int min = 7;
            for (int subset = 1; subset < 64; subset++) {
                int bits = subset;
                var rows = IntStream.range(0, 6).filter(i -> (bits & (1 << i)) != 0).boxed().toList();
                int moves = rows.getLast() / 2 - rows.getFirst() / 2;
                if (moves == 0 || rows.stream().map(i -> i % 2).distinct().count() < 2) continue;
                long travel = moves * 60L + (rows.size() - 1) * 110L;
                for (int i = 1; i < rows.size(); i++) {
                    if (rows.get(i) / 2 == rows.get(i - 1) / 2) travel += 10;
                }
                if (travel > budget) continue;
                boolean valid = true;
                for (String area : List.of("NOSE", "NECK")) {
                    var sharp = rows.stream().map(i -> probes.get(i).areas().get(area))
                            .filter(s -> s.detail() == 10).toList();
                    valid &= sharp.stream().anyMatch(Sample::shadows) && sharp.stream().anyMatch(Sample::highlights);
                }
                if (valid) min = Math.min(min, rows.size());
            }
            var plan = planner(probes, 6, budget);
            assertEquals(min < 7, plan.select());
            if (min < 7) assertEquals(min, plan.selected().size());
        }
    }

    @Test
    void rejectsUnboundedOrNonBracketCalibration() {
        for (var offsets : List.of(List.of(1., 2.), List.of(0., .0000001), List.of(0., Double.NaN))) {
            assertThrows(IllegalArgumentException.class, () -> new Grid(3, 1, offsets, 0));
        }
        assertThrows(IllegalArgumentException.class, () -> new Grid(8, 1, List.of(0., 1., 2., 3.), 0));
        assertThrows(IllegalArgumentException.class, () -> new Limits(0, 24));
    }
}
