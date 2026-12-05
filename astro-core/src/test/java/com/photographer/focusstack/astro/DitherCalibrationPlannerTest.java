package com.photographer.focusstack.astro;

import com.photographer.focusstack.astro.DitherCalibrationPlanner.*;
import com.photographer.focusstack.common.model.FrameTransform;
import java.awt.image.BufferedImage;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DitherCalibrationPlannerTest {
    private static Exposure at(int x, int y) { return new Exposure(x, y, List.of()); }

    @Test void exactPeriodicBenchmarkMatchesSquareAndEveryLostFrame() {
        var square = List.of(at(0,0), at(1,0), at(0,1), at(1,1));
        var p = new Problem(4, 4, Boundary.PERIODIC, List.of(), square, List.of(), true);
        var r = DitherCalibrationPlanner.evaluate(p);
        assertEquals("3/4", r.measured().worstSkyContrastVariance());
        assertEquals(4, r.afterDropping().size());
        assertTrue(r.afterDropping().stream().allMatch(q -> "9/8".equals(q.worstSkyContrastVariance())));
        var repeated = DitherCalibrationPlanner.evaluate(new Problem(4, 4, Boundary.PERIODIC, null,
                List.of(at(0,0), at(1,0)), List.of(at(0,0), at(0,1)), true));
        assertEquals(4, repeated.measured().observedSkyGauges());
        assertEquals(List.of(1), repeated.bestAdditionalIndices());
        assertEquals("9/8", repeated.afterAdding().get(1).quality().worstSkyContrastVariance());
    }

    @Test void ranksConnectedCandidatesByExactContrastEvenWithAnUnusedSensor() {
        var shifts = List.of(at(0,0), at(0,0), at(1,0));
        var candidates = List.of(at(0,0), at(1,0));
        var complete = DitherCalibrationPlanner.evaluate(new Problem(2,1,Boundary.PERIODIC,null,shifts,candidates,false));
        assertEquals("3/4", complete.measured().worstSkyContrastVariance());
        assertEquals(List.of("2/3","1/2"), complete.afterAdding().stream()
                .map(result -> result.quality().worstSkyContrastVariance()).toList());
        assertEquals(List.of(1), complete.bestAdditionalIndices());
        // One detector node disappears; two parallel measurement paths become one.
        var masked = DitherCalibrationPlanner.evaluate(new Problem(2,1,Boundary.PERIODIC,List.of(0),shifts,candidates,false));
        assertEquals("3/2", masked.measured().worstSkyContrastVariance());
        assertEquals(List.of("4/3","1"), masked.afterAdding().stream()
                .map(result -> result.quality().worstSkyContrastVariance()).toList());
        assertEquals(List.of(1), masked.bestAdditionalIndices());
    }

    @Test void cropAndExposureSpecificMasksChangeBothConnectivityAndCounts() {
        var frames = List.of(new Exposure(0,0,List.of(0)), at(1,0));
        var crop = DitherCalibrationPlanner.evaluate(new Problem(3, 1, Boundary.CROP, List.of(2), frames, List.of(), true));
        assertEquals(1, crop.measured().missingSkyCells());
        assertEquals(3, crop.measured().observations());
        assertEquals(2, crop.measured().unresolvedSkyPairs());
        assertEquals("UNIDENTIFIABLE", crop.measured().varianceStatus());
        assertEquals(2, crop.afterDropping().get(1).missingSkyCells());
        assertThrows(IllegalArgumentException.class, () -> DitherCalibrationPlanner.evaluate(
                new Problem(3, 1, Boundary.CROP, List.of(3), frames, List.of(), false)));
    }

    @Test void honorsLargeGraphAndWorkLimitsWithoutManufacturingVariance() {
        var p = new Problem(128, 64, Boundary.CROP, null, List.of(at(0,0),at(1,0),at(0,1)), List.of(), false);
        assertEquals("EXACT_SOLVE_LIMIT", DitherCalibrationPlanner.evaluate(p).measured().varianceStatus());
        var frames = java.util.Collections.nCopies(24, at(0,0));
        assertThrows(IllegalArgumentException.class, () -> DitherCalibrationPlanner.evaluate(
                new Problem(512, 512, Boundary.CROP, null, frames, List.of(), true)));
    }

    @Test void validatesPhysicalRegistrationAndRecoversMeasuredTranslations() {
        var estimator = new RegisteredDitherStack();
        var a = estimator.extract(SyntheticStarImageGenerator.generate(128,128,15,150));
        var b = estimator.extract(SyntheticStarImageGenerator.generate(128,128,15,150,2,0));
        var blank = estimator.extract(new BufferedImage(128,128,BufferedImage.TYPE_BYTE_GRAY));
        var r = estimator.plan(List.of(a,b,blank), new RegisteredDitherStack.Patch(4,4,2,0.2,null,
                Map.of(1,List.of(3)),List.of(),false));
        assertEquals(List.of(0,1), r.acceptedFrames());
        assertEquals(List.of(2), r.rejectedFrames());
        var shifts = r.problem().exposures();
        assertEquals(1, shifts.get(0).dx() - shifts.get(1).dx());
        assertEquals(List.of(3), shifts.get(1).excludedSensorCells());
        assertEquals(Boundary.CROP, r.problem().boundary());
        assertThrows(IllegalArgumentException.class, () -> Exposure.registered(new FrameTransform(0,1,0,1.0),2,0.1,null));
        assertThrows(IllegalArgumentException.class, () -> Exposure.registered(new FrameTransform(3,2,0,1.0),2,0.1,null));
    }
}
