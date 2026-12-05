package com.photographer.focusstack.analysis.service;

import com.photographer.focusstack.common.analysis.SharpnessMap;
import de.regelsuche.measurement.MinimumCover;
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
        var cover = MinimumCover.solve(target, sets, maxSearchNodes, false, units -> {});
        return new Report(cols, rows, required, List.copyOf(prefix), first, unresolved.stream().boxed().toList(), cover.greedy(),
                cover.selected(), cover.status().name(), Math.toIntExact(cover.nodes()));
    }
}
