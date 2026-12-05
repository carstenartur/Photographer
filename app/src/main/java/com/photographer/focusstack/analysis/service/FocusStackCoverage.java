package com.photographer.focusstack.analysis.service;

import com.photographer.focusstack.common.analysis.SharpnessMap;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;

/** Spatial coverage for equally registered frames, in acquisition order. All indices are zero based. */
public final class FocusStackCoverage {
    private FocusStackCoverage() {}

    public static final int MAX_FRAMES = 48;
    public static final int MAX_TILES = 16_384;

    public record FrameMap(int imageWidth, int imageHeight, SharpnessMap map) {}
    public record Report(int columns, int rows, int requiredTiles, List<Integer> coveredTilesPerPrefix,
            Integer firstCoveredPrefixLength, List<Integer> unresolvedTiles, List<Integer> greedyFrames,
            List<Integer> selectedFrames, String subsetStatus, int searchNodes) {}

    public static Report evaluate(List<FrameMap> frames, double threshold, List<Integer> tiles, int maxSearchNodes) {
        if (frames == null || frames.isEmpty() || frames.size() > MAX_FRAMES)
            throw new IllegalArgumentException("Supply 1 to " + MAX_FRAMES + " registered frames");
        if (!(threshold > 0 && threshold <= 1)) throw new IllegalArgumentException("threshold must be in (0,1]");
        if (maxSearchNodes < 1 || maxSearchNodes > 100_000)
            throw new IllegalArgumentException("maxSearchNodes must be in 1..100000");
        FrameMap reference = frames.getFirst();
        SharpnessMap base = reference.map();
        int cols = base.width(), rows = base.height();
        if (cols < 1 || rows < 1 || (long) cols * rows > MAX_TILES ||
                reference.imageWidth() < 1 || reference.imageHeight() < 1 || base.blockSize() < 1 ||
                cols != Math.ceilDiv(reference.imageWidth(), base.blockSize()) ||
                rows != Math.ceilDiv(reference.imageHeight(), base.blockSize()))
            throw new IllegalArgumentException("Invalid spatial grid or too many tiles");
        int size = cols * rows;
        var target = new BitSet(size);
        if (tiles == null) target.set(0, size);
        else {
            for (Integer index : tiles) {
                if (index == null || index < 0 || index >= size) throw new IllegalArgumentException("ROI tile outside grid");
                target.set(index);
            }
            if (target.isEmpty()) throw new IllegalArgumentException("Choose at least one ROI tile");
        }
        var sets = new ArrayList<BitSet>();
        var prefix = new ArrayList<Integer>();
        var covered = new BitSet(size);
        Integer first = null;
        int required = target.cardinality();
        for (FrameMap frame : frames) {
            SharpnessMap m = frame.map();
            if (frame.imageWidth() != reference.imageWidth() || frame.imageHeight() != reference.imageHeight() ||
                    m.width() != cols || m.height() != rows || m.blockSize() != base.blockSize() ||
                    m.scores() == null || m.scores().length != rows)
                throw new IllegalArgumentException("Frames must share registered image and tile dimensions");
            var passes = new BitSet(size);
            for (int y = 0; y < rows; y++) {
                if (m.scores()[y] == null || m.scores()[y].length != cols)
                    throw new IllegalArgumentException("Ragged score grid");
                for (int x = 0; x < cols; x++) {
                    double score = m.scores()[y][x];
                    if (!(score >= 0 && score <= 1)) throw new IllegalArgumentException("Scores must be in [0,1]");
                    if (score >= threshold && target.get(y * cols + x)) passes.set(y * cols + x);
                }
            }
            sets.add(passes);
            covered.or(passes);
            int count = covered.cardinality();
            prefix.add(count);
            if (first == null && count == required) first = prefix.size();
        }
        var unresolved = (BitSet) target.clone();
        unresolved.andNot(covered);
        if (!unresolved.isEmpty()) return new Report(cols, rows, required, List.copyOf(prefix), null,
                unresolved.stream().boxed().toList(), List.of(), List.of(), "UNCOVERED", 0);
        List<Integer> greedy = greedy(sets, target);
        var solver = new CoverSearch(sets, target, greedy, maxSearchNodes);
        solver.run(0, new BitSet(size), new ArrayList<>());
        return new Report(cols, rows, required, List.copyOf(prefix), first, List.of(), greedy,
                solver.best, solver.limited ? "SEARCH_LIMIT" : "MINIMUM", solver.nodes);
    }

    private static List<Integer> greedy(List<BitSet> sets, BitSet target) {
        var remaining = (BitSet) target.clone();
        var chosen = new ArrayList<Integer>();
        while (!remaining.isEmpty()) {
            int best = -1, most = 0;
            for (int i = 0; i < sets.size(); i++) {
                var extra = (BitSet) sets.get(i).clone();
                extra.and(remaining);
                if (extra.cardinality() > most) { best = i; most = extra.cardinality(); }
            }
            remaining.andNot(sets.get(best));
            chosen.add(best);
        }
        return List.copyOf(chosen);
    }

    private static final class CoverSearch {
        final List<BitSet> sets;
        final BitSet[] suffix;
        final int required, budget, lowerBound;
        int nodes;
        boolean limited;
        List<Integer> best;

        CoverSearch(List<BitSet> sets, BitSet target, List<Integer> greedy, int budget) {
            this.sets = sets;
            this.required = target.cardinality();
            this.budget = budget;
            this.best = greedy;
            int largest = sets.stream().mapToInt(BitSet::cardinality).max().orElseThrow();
            lowerBound = Math.ceilDiv(required, largest);
            suffix = new BitSet[sets.size() + 1];
            suffix[sets.size()] = new BitSet();
            for (int i = sets.size() - 1; i >= 0; i--) {
                suffix[i] = (BitSet) suffix[i + 1].clone();
                suffix[i].or(sets.get(i));
            }
        }

        void run(int i, BitSet covered, ArrayList<Integer> selected) {
            if (limited || best.size() == lowerBound) return;
            if (nodes >= budget) { limited = true; return; }
            nodes++;
            if (covered.cardinality() == required) { best = List.copyOf(selected); return; }
            if (i == sets.size() || selected.size() + 1 >= best.size()) return;
            var possible = (BitSet) covered.clone();
            possible.or(suffix[i]);
            if (possible.cardinality() != required) return;
            var withFrame = (BitSet) covered.clone();
            withFrame.or(sets.get(i));
            if (!withFrame.equals(covered)) {
                selected.add(i);
                run(i + 1, withFrame, selected);
                selected.removeLast();
            }
            run(i + 1, covered, selected);
        }
    }
}
