package com.photographer.focusstack.cr3.cli;

import com.photographer.focusstack.cr3.decode.Cr3PreparedRaw;
import com.photographer.focusstack.cr3.processing.BlackLevel;
import com.photographer.focusstack.cr3.raw.Cr3RawImage;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class CalibrationInsightsTest {
    private static double time(int level) { return level > 10 ? .05 * Math.pow(1.5,level-10) : Math.max(1,level*level)/2000.; }

    private static SensorSample frame(int level, boolean varying) {
        int n = Math.min(level,10);
        int[] values = new int[128*128];
        for (int i = 0; i < values.length; i++) values[i] = 100+20*n*n+(varying ? ((i&2)==0 ? -2 : 2) : 0);
        var image = new Cr3RawImage(128,128,values,14,Cr3RawImage.BayerPattern.RGGB);
        return new SensorSample("G5",125,4,time(level),new Cr3PreparedRaw(image, BlackLevel.global(100),0,0,
                new double[4],16283,new double[3][3],1),8.8);
    }

    private static void add(CalibrationSeries series, int level, int offset) {
        var image = new BufferedImage(100,100,BufferedImage.TYPE_INT_RGB);
        int code = Math.min(level,10)*25 + offset;
        for (int y=0; y<100; y++) for (int x=0; x<100; x++) image.setRGB(x,y,code*0x010101);
        series.measure(frame(level,false), frame(level,true), time(level), level==0 ? null : image);
    }

    private static CalibrationSeries.Profiles sweep(List<Integer> indices) {
        var series = new CalibrationSeries();
        add(series,0,0);
        for (int index : indices) add(series,index+1,0);
        series.fit("cam");
        assertThrows(IllegalArgumentException.class, () -> series.finish("cam"));
        for (int i=0; i<3; i++) add(series,indices.get(series.controlIndex(i))+1,1);
        var profile = series.finish("cam");
        assertEquals(6,profile.quality().checks());
        assertTrue(profile.quality().rmse()<.02);
        assertEquals(8.8,profile.quality().focalMm());
        return profile;
    }

    @Test void reducedSweepStillPassesFreshChecksAndRetainsBothPlateauPoints() {
        var grid = IntStream.rangeClosed(1,16).mapToObj(CalibrationInsightsTest::time).toList();
        var full = AdaptiveExposure.select(grid,null);
        var previous = sweep(full);
        var selected = AdaptiveExposure.select(grid,previous);
        assertTrue(selected.size() < full.size());
        assertTrue(selected.containsAll(List.of(0,14,15)));
        var repeat = sweep(selected);
        assertArrayEquals(CalibrationSeries.metrics(previous).range(),CalibrationSeries.metrics(repeat).range());
        assertNull(CalibrationSeries.metrics(repeat).inputNoise());
        assertEquals(16, AdaptiveExposure.select(grid.reversed(),previous).size());
        System.out.printf("Synthetic sweep %d -> %d flat levels, control RMSE %.6f -> %.6f%n",
                full.size(),selected.size(),previous.quality().rmse(),repeat.quality().rmse());
    }

    @Test void rejectsIndependentPreviewDrift() {
        var series = new CalibrationSeries();
        for (int i=0;i<=16;i++) add(series,i,0);
        series.fit("cam");
        assertThrows(IllegalArgumentException.class, () -> add(series,7,60));
    }
}
