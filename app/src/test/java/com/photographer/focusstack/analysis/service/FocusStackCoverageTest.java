package com.photographer.focusstack.analysis.service;

import com.photographer.focusstack.common.analysis.SharpnessMap;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import javax.imageio.ImageIO;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FocusStackCoverageTest {
    static byte[] png(boolean left) throws Exception {
        var img = new BufferedImage(128, 64, BufferedImage.TYPE_BYTE_GRAY);
        for (int y = 4; y < 60; y++) for (int i = 4; i < 60; i++)
            img.getRaster().setSample(left ? i : i + 64, y, 0, (i + y) % 2 * 255);
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(img, "PNG", bytes);
        return bytes.toByteArray();
    }

    static FocusStackCoverage.FrameMap map(double... scores) {
        return new FocusStackCoverage.FrameMap(scores.length * 16,16,
                new SharpnessMap(scores.length,1,16,new double[][]{scores},0));
    }

    @Test void equallySharpRealPngFilesProduceDifferentStoppingDecisions() throws Exception {
        var decoder = new ImageJProcessor();
        var left = decoder.coverageMap(png(true), 64);
        var right = decoder.coverageMap(png(false), 64);
        assertEquals(left.map().overallScore(), right.map().overallScore(), 1e-10);
        var complete = FocusStackCoverage.evaluate(List.of(left,left,left,right), 0.3, null, 200);
        assertEquals(4, complete.firstCoveredPrefixLength());
        assertEquals(List.of(1,1,1,2), complete.coveredTilesPerPrefix());
        assertEquals(2, complete.selectedFrames().size());
        assertEquals("MINIMUM", complete.subsetStatus());
        var incomplete = FocusStackCoverage.evaluate(List.of(left,left,left,left),0.3,null,200);
        assertNull(incomplete.firstCoveredPrefixLength());
        assertEquals(List.of(1), incomplete.unresolvedTiles());
        assertEquals(1, FocusStackCoverage.evaluate(List.of(left),0.3,List.of(0),5).firstCoveredPrefixLength());
        assertThrows(IllegalArgumentException.class, () -> decoder.coverageMap(new byte[]{1,2},64));
    }

    @Test void beatsGreedyAndDistinguishesExhaustedBudget() {
        var sets = List.of(map(1,1,1,1,0,0),map(1,1,0,0,1,0),map(0,0,1,1,0,1));
        var r = FocusStackCoverage.evaluate(sets,1,null,500);
        assertEquals(List.of(0,1,2), r.greedyFrames());
        assertEquals(List.of(1,2), r.selectedFrames());
        assertEquals("MINIMUM", r.subsetStatus());
        var limited = FocusStackCoverage.evaluate(sets,1,null,1);
        assertEquals("SEARCH_LIMIT", limited.subsetStatus());
        assertEquals(limited.greedyFrames(), limited.selectedFrames());
        assertThrows(IllegalArgumentException.class, () -> FocusStackCoverage.evaluate(sets,0,null,1));
        assertThrows(IllegalArgumentException.class, () -> FocusStackCoverage.evaluate(sets,1,List.of(6),1));
        var a = map(1,0);
        var different = new FocusStackCoverage.FrameMap(a.imageWidth()-1,a.imageHeight(),a.map());
        assertThrows(IllegalArgumentException.class, () -> FocusStackCoverage.evaluate(List.of(a,different),1,null,1));
    }

    @Test void equallySmallCoversRetainTheProvenGreedyFrameOrder() {
        var frames = List.of(map(1, 0, 0), map(0, 1, 1), map(1, 1, 0));
        var report = FocusStackCoverage.evaluate(frames, 1, null, 1);
        assertEquals(List.of(1, 0), report.greedyFrames());
        assertEquals(report.greedyFrames(), report.selectedFrames());
        assertEquals("MINIMUM", report.subsetStatus());
    }

    @Test void exactCertificateMatchesIndependentSubsetEnumeration() {
        var random = new Random(123);
        for (int trial = 0; trial < 80; trial++) {
            int frames = 8, cells = 6;
            var maps = new ArrayList<FocusStackCoverage.FrameMap>();
            int[] bitMasks = new int[frames];
            for (int f = 0; f < frames; f++) {
                bitMasks[f] = random.nextInt(1 << cells);
                double[] scores = new double[cells];
                for (int i = 0; i < cells; i++) scores[i] = bitMasks[f] >> i & 1;
                maps.add(map(scores));
            }
            int min = frames + 1;
            for (int subset = 1; subset < 1 << frames; subset++) {
                int union = 0;
                for (int f = 0; f < frames; f++) if ((subset & 1 << f) != 0) union |= bitMasks[f];
                if (union == (1 << cells) - 1) min = Math.min(min, Integer.bitCount(subset));
            }
            var r = FocusStackCoverage.evaluate(maps,1,null,1000);
            if (min > frames) assertEquals("UNCOVERED", r.subsetStatus());
            else {
                assertEquals(min, r.selectedFrames().size());
                assertEquals("MINIMUM", r.subsetStatus());
                int witness = 0;
                for (int i : r.selectedFrames()) witness |= bitMasks[i];
                assertEquals((1 << cells) - 1, witness);
            }
        }
    }
}
