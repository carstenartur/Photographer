package com.photographer.focusstack.cr3.cli;

import de.regelsuche.measurement.MinimumCover;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;

/** Reuse measured coverage only when the previous sweep matches this shutter grid. */
public final class AdaptiveExposure {
    private AdaptiveExposure() {}

    public static List<Integer> select(List<Double> grid, CalibrationSeries.Profiles previous) {
        var full = java.util.stream.IntStream.range(0, grid.size()).boxed().toList();
        if (grid.size() <= 10 || previous == null || previous.quality() == null) return full;
        var points = previous.quality().points();
        if (points == null || points.size() != grid.size()) return full;
        var needs = new BitSet();
        // Nine colour constraints, seven exposure intervals, both saturation samples and the first level.
        needs.set(0,19);
        var coverage = new ArrayList<BitSet>();
        for (int i = 0; i < grid.size(); i++) {
            var p = points.get(i);
            if (p.seconds() != grid.get(i) || p.signal().length != 3) return full;
            var set = new BitSet();
            for (int c = 0; c < 3; c++) {
                double y = p.signal()[c];
                if (y <= .15) set.set(c*3);
                if (y >= .3 && y <= .7) set.set(c*3+1);
                if (y >= .95) set.set(c*3+2);
            }
            if (i < grid.size()-2) set.set(9 + i * 7 / (grid.size()-2));
            else set.set(16 + grid.size()-1-i);
            if (i == 0) set.set(18);
            coverage.add(set);
        }
        var result = MinimumCover.solve(needs, coverage, 100000, false, ignored -> {});
        if (result.status() != MinimumCover.Status.MINIMUM) return full;
        var chosen = new BitSet();
        result.selected().forEach(chosen::set);
        // Keep the entire shoulder and prevent gaps wider than one skipped level.
        for (int i = 1; i < grid.size()-2; i++) {
            double green = points.get(i).signal()[1];
            if (green >= .2 && green < .99 || !chosen.get(i-1) && !chosen.get(i+1)) chosen.set(i);
        }
        return chosen.stream().boxed().toList();
    }
}
