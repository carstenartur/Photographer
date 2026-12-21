package com.photographer.focusstack.cr3.cli;

import com.photographer.focusstack.cr3.decode.Cr3PreparedRaw;
import com.photographer.focusstack.cr3.processing.BlackLevel;
import com.photographer.focusstack.cr3.raw.Cr3RawImage;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CalibrationTest {
    private static SensorSample frame(int level, boolean varying) {
        int[] values = new int[256*192];
        for (int i = 0; i < values.length; i++) values[i] = 100+level+(varying ? ((i&2)==0 ? -2 : 2) : 0);
        var image = new Cr3RawImage(256,192,values,14,Cr3RawImage.BayerPattern.RGGB);
        return new SensorSample("G5",125,4,.1,new Cr3PreparedRaw(image, BlackLevel.global(100),0,0,
                new double[4],16283,new double[3][3],1));
    }

    @Test
    void pairRemovesStaticSignalAndDividesDifferenceVarianceByTwo() {
        var first = frame(100,false);
        var pair = first.pair(frame(100,true));
        for (double variance : pair.variance()) assertEquals(2,variance,.001);
        assertThrows(IllegalArgumentException.class, () -> first.pair(first));
    }

    private static List<SensorCalibration.Point> sweep() {
        var data = new ArrayList<SensorCalibration.Point>();
        data.add(new SensorCalibration.Point(0,0,4));
        for (int t : new int[]{1,2,4,8,16,32,64}) {
            int signal = Math.min(2000,t*100);
            data.add(new SensorCalibration.Point(t,signal,4+.25*signal));
        }
        return data;
    }

    @Test
    void recoversKnownNoiseSlopeAndRejectsAnUnfinishedSweep() {
        var points = sweep();
        var c = SensorCalibration.fitSite(points);
        assertEquals(.25,c.shotSlope(),1e-8);
        assertEquals(16,c.lastLinearSeconds());
        assertEquals(2000,c.saturation());
        assertTrue(c.validationRmse() < c.baselineRmse());
        assertThrows(IllegalArgumentException.class, () -> SensorCalibration.fitSite(points.subList(0,7)));
    }

    @Test
    void rejectsMixedSetupAndUsesMeasuredMosaicForPreview() {
        var c = SensorCalibration.fitSite(sweep());
        var profile = new SensorCalibration("G5",125,4,14,new SensorCalibration.Channel[]{c,c,c,c});
        var observations = new ArrayList<LiveCalibration.Observation>();
        for (int level = 0; level <= 10; level++) {
            var frame = frame(level*level*20,false);
            profile.check(frame);
            var preview = new BufferedImage(100,100,BufferedImage.TYPE_INT_RGB);
            for (int y = 0; y < 100; y++) for (int x = 0; x < 100; x++) preview.setRGB(x,y,level*25*0x010101);
            observations.add(LiveCalibration.observe(preview,frame,profile));
        }
        var result = LiveCalibration.fit(observations,profile,"cam");
        assertEquals(.25,result.curves()[0][125],1e-8);
        assertEquals(3,result.support().length);
        assertTrue(result.errors()[1] < .02);
        observations.removeLast();
        assertThrows(IllegalArgumentException.class, () -> LiveCalibration.fit(observations,profile,"cam"));
        var wrong = new SensorCalibration("Other",125,4,14,profile.channels());
        assertThrows(IllegalArgumentException.class, () -> wrong.check(frame(1,false)));
    }

    @Test
    void independentResponseSweep(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        var path = dir.resolve("response.tsv");
        java.nio.file.Files.writeString(path, """
                train\t1\t1
                train\t3\t9
                train\t5\t25
                train\t9\t81
                validation\t2\t4
                validation\t4\t16
                test\t6\t36
                test\t8\t64
                """);
        var report = ResponseModels.read(path,"iso-noise");
        assertTrue(report.improved());
        assertEquals("square",report.selected().basis());
        assertEquals(0,report.selectedTestRmse(),1e-8);
        assertThrows(IllegalArgumentException.class, () -> ResponseModels.read(path,"unknown"));
    }

    @Test
    void rejectsUnusableTrialsAndSeparatesFocusFromBrightness() {
        var c = SensorCalibration.fitSite(sweep());
        var profile = new SensorCalibration("G5",125,4,14,new SensorCalibration.Channel[]{c,c,c,c});
        var dark = RawPlan.tile(frame(0,false),profile,0);
        var saturated = RawPlan.tile(frame(2500,false),profile,1);
        var good = RawPlan.tile(frame(1200,false),profile,2);
        assertFalse(dark.highlights() || dark.shadows());
        assertFalse(saturated.highlights() || saturated.shadows());
        assertTrue(good.shadows() && good.highlights());
        var shots = List.of(new RawPlan.Trial(0,.1,List.of(good)));
        assertEquals("MINIMUM",RawPlan.select(shots,false,1).status());
        assertEquals("UNCOVERED",RawPlan.select(shots,true,1).status());
    }

    @Test
    void jointlyCoversFocusAndExposureAndRespectsBudget() {
        var both = new RawPlan.Tile(true,true,1);
        var blurred = new RawPlan.Tile(true,true,.01);
        var light = new RawPlan.Tile(false,true,1);
        var dark = new RawPlan.Tile(true,false,1);
        var trials = List.of(new RawPlan.Trial(0,.01,List.of(light,blurred)),
                new RawPlan.Trial(0,.1,List.of(dark,blurred)),
                new RawPlan.Trial(1,.02,List.of(blurred,both)));
        assertEquals(List.of(1,2),RawPlan.select(trials.subList(0,2),false,2).selected());
        assertEquals(List.of(1,2,3),RawPlan.select(trials,true,3).selected());
        assertEquals("OVER_BUDGET",RawPlan.select(trials,true,2).status());
        assertEquals("UNCOVERED",RawPlan.select(trials.subList(0,1),true,3).status());
    }

    @Test
    void matchesExhaustiveMinimumOnIndependentCoverageMatrices() {
        var random = new java.util.Random(47);
        for (int round = 0; round < 100; round++) {
            int[] masks = random.ints(8,0,256).toArray();
            var trials = Arrays.stream(masks).mapToObj(mask -> {
                var tiles = new ArrayList<RawPlan.Tile>();
                for (int i = 0; i < 8; i+=2) tiles.add(new RawPlan.Tile((mask & (1<<i)) != 0,
                        (mask & (2<<i)) != 0,1));
                return new RawPlan.Trial(0,.1,tiles);
            }).toList();
            int best = 9;
            for (int subset = 1; subset < 256; subset++) {
                int union = 0;
                for (int k = 0; k < 8; k++) if ((subset & (1<<k)) != 0) union |= masks[k];
                if (union == 255) best = Math.min(best,Integer.bitCount(subset));
            }
            var plan = RawPlan.select(trials,true,8);
            if (best == 9) assertEquals("UNCOVERED",plan.status());
            else {
                assertEquals(best,plan.selected().size());
                assertEquals(255,plan.selected().stream().mapToInt(i -> masks[i-1]).reduce(0,(a,b) -> a|b));
            }
        }
    }
}
