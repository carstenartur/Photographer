package com.photographer.focusstack.cr3.cli;

import de.regelsuche.measurement.MinimumCover;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;

/** Selects a subset of measured trials in capture order. No extrapolation across focus or EV. */
record RawPlan(String status, List<Integer> selected, List<String> missing, List<Trial> trials) {
    static final int COLS = 4, ROWS = 3;
    record Tile(boolean shadows, boolean highlights, double detail) {}
    record Trial(int focus, double seconds, List<Tile> tiles) {}

    static RawPlan read(Path table, SensorCalibration profile, boolean stack, int budget) throws Exception {
        var trials = new ArrayList<Trial>();
        var paths = new java.util.HashSet<Path>();
        int last = -1;
        int width = 0, height = 0;
        int orientation = 0;
        for (String line : Files.readAllLines(table)) {
            if (line.isBlank() || line.startsWith("#")) continue;
            var fields = line.split("\t");
            if (fields.length != 2 || trials.size() >= 48) throw new IllegalArgumentException("Expected focus index and CR3");
            int focus = Integer.parseInt(fields[0]);
            Path path = table.resolveSibling(fields[1]).toRealPath();
            if (focus < 0 || focus < last || (!stack && last >= 0 && last != focus) || !paths.add(path)) {
                throw new IllegalArgumentException("Use distinct trials in one forward sweep, fixed focus for HDR");
            }
            var sample = SensorSample.read(path);
            profile.check(sample);
            if (last == -1) {
                width = sample.raw().image().width();
                height = sample.raw().image().height();
                orientation = sample.raw().orientation();
            }
            if (orientation != sample.raw().orientation() || width != sample.raw().image().width() || height != sample.raw().image().height()) {
                throw new IllegalArgumentException("Different frame geometry");
            }
            last = focus;
            var tiles = new ArrayList<Tile>();
            for (int i = 0; i < COLS*ROWS; i++) tiles.add(tile(sample,profile,i));
            trials.add(new Trial(focus,sample.seconds(),tiles));
        }
        return select(trials,stack,budget);
    }

    static Tile tile(SensorSample frame, SensorCalibration profile, int index) {
        int w = frame.raw().image().width(), h = frame.raw().image().height();
        if (w < 256 || h < 192) throw new IllegalArgumentException("Image too small");
        double[] low = new double[1024], high = new double[1024];
        double contrast = 0;
        int n = 0;
        for (int row = 0; row < 32; row++) {
            for (int col = 0; col < 32; col++) {
                int x = (int) ((index%COLS+(col+.5)/32)*w/COLS) & ~1;
                int y = (int) ((index/COLS+(row+.5)/32)*h/ROWS) & ~1;
                low[n] = Double.POSITIVE_INFINITY;
                for (int k = 0; k < 4; k++) {
                    int u = x+(k&1), v = y+(k>>1);
                    int c = frame.site(u,v);
                    var sensor = profile.channels()[c];
                    double signal = frame.signal(u,v);
                    double noise = sensor.noise(signal);
                    low[n] = Math.min(low[n],signal/noise);
                    high[n] = Math.max(high[n],signal/sensor.saturation());
                    if ((c == 1 || c == 2) && signal > 5*noise && signal < .95*sensor.saturation()) {
                        int adjacent = u+2 < w ? u+2 : u-2;
                        int below = v+2 < h ? v+2 : v-2;
                        double gradient = Math.hypot(signal-frame.signal(adjacent,v),signal-frame.signal(u,below));
                        contrast += Math.min(1,Math.max(0,gradient-3*noise)/signal);
                    }
                }
                n++;
            }
        }
        Arrays.sort(low);
        Arrays.sort(high);
        return new Tile(low[102] >= 5 && high[102] < .95, high[1013] <= .95 && low[1013] >= 5, contrast/(2*n));
    }

    static RawPlan select(List<Trial> trials, boolean stack, int budget) {
        if (trials.isEmpty() || budget < 1 || budget > 48) throw new IllegalArgumentException("Need trials and a 1–48 frame budget");
        int count = trials.getFirst().tiles.size();
        var needs = new BitSet();
        needs.set(0,2*count);
        var peak = new double[count];
        for (var t : trials) {
            for (int i = 0; i < count; i++) peak[i] = Math.max(peak[i], t.tiles.get(i).detail);
        }
        var uncovered = (BitSet) needs.clone();
        var sets = new ArrayList<BitSet>();
        for (var t : trials) {
            var set = new BitSet();
            for (int i = 0; i < count; i++) {
                var sample = t.tiles.get(i);
                if (stack && sample.detail < Math.max(.002,.85*peak[i])) continue;
                if (sample.shadows) set.set(i*2);
                if (sample.highlights) set.set(i*2+1);
            }
            uncovered.andNot(set);
            sets.add(set);
        }
        if (!uncovered.isEmpty()) return new RawPlan("UNCOVERED", List.of(), uncovered.stream()
                .mapToObj(i -> "tile " + (i/2+1) + (i%2 == 0 ? " shadows" : " highlights")).toList(), trials);
        var result = MinimumCover.solve(needs,sets,200000,false,ignored -> {});
        if (result.status() != MinimumCover.Status.MINIMUM) return new RawPlan("SEARCH_LIMIT",List.of(),List.of(),trials);
        if (result.selected().size() > budget) return new RawPlan("OVER_BUDGET",List.of(),List.of(),trials);
        return new RawPlan("MINIMUM",result.selected().stream().sorted().map(i -> i+1).toList(),List.of(),trials);
    }
}
