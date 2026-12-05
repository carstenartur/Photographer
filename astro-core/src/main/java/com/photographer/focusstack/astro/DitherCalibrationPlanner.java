package com.photographer.focusstack.astro;

import com.photographer.focusstack.common.model.FrameTransform;
import de.regelsuche.measurement.EffectiveResistance;
import de.regelsuche.measurement.Fraction;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.stream.IntStream;

/** Identifiability of additive sky + detector offsets under registered translations on one monochrome plane. */
public final class DitherCalibrationPlanner {
    private DitherCalibrationPlanner() {}

    public enum Boundary { CROP, PERIODIC }

    public record Exposure(int dx, int dy, List<Integer> excludedSensorCells) {
        public Exposure {
            excludedSensorCells = excludedSensorCells == null ? List.of() : List.copyOf(excludedSensorCells);
        }

        /** The transform maps sensor to reference pixels. Subpixel and rotated inputs need a different model. */
        public static Exposure registered(FrameTransform transform, int sensorPixelsPerCell,
                double toleranceInCells, List<Integer> excluded) {
            if (transform == null || transform.rotationDeg() != 0 ||
                    (transform.scale() != null && transform.scale() != 1.0)) {
                throw new IllegalArgumentException("A translation-only registration is required");
            }
            if (sensorPixelsPerCell < 1 || !(toleranceInCells >= 0 && toleranceInCells < 0.5)) {
                throw new IllegalArgumentException("Invalid cell pitch or registration tolerance");
            }
            return new Exposure(cellShift(transform.translationX() / sensorPixelsPerCell, toleranceInCells),
                    cellShift(transform.translationY() / sensorPixelsPerCell, toleranceInCells), excluded);
        }

        private static int cellShift(double shift, double tolerance) {
            double rounded = Math.rint(shift);
            if (!Double.isFinite(shift) || Math.abs(shift - rounded) > tolerance ||
                    rounded < Integer.MIN_VALUE || rounded > Integer.MAX_VALUE) {
                throw new IllegalArgumentException("Translation lies outside the integer-cell tolerance");
            }
            return (int) rounded;
        }
    }

    public record Problem(int width, int height, Boundary boundary, List<Integer> badSensorCells,
            List<Exposure> exposures, List<Exposure> candidateExposures, Boolean testLossOfOne) {
        public Problem {
            testLossOfOne = Boolean.TRUE.equals(testLossOfOne);
            if (width < 1 || height < 1 || (long) width * height > 262_144) {
                throw new IllegalArgumentException("Select a patch of 1 to 262144 monochrome cells");
            }
            if (boundary == null || exposures == null) throw new IllegalArgumentException("Supply boundary and exposures");
            badSensorCells = badSensorCells == null ? List.of() : List.copyOf(badSensorCells);
            exposures = List.copyOf(exposures);
            candidateExposures = candidateExposures == null ? List.of() : List.copyOf(candidateExposures);
            if (exposures.isEmpty() || exposures.size() + (long) candidateExposures.size() > 256) {
                throw new IllegalArgumentException("Supply 1 to 256 exposures including candidates");
            }
        }
    }

    /**
     * Each gauge is a connected component containing an observed sky point. Missing sky points are
     * always counted in unresolvedSkyPairs. Variance is for a difference between sky values, in units of
     * independent, equal single-observation variance. A null value carries the stated reason.
     */
    public record Quality(int missingSkyCells, int observedSkyGauges, long unresolvedSkyPairs,
            long observations, String worstSkyContrastVariance, String varianceStatus) {}
    public record Candidate(int index, Quality quality) {}
    public record Report(Quality measured, List<Quality> afterDropping, List<Candidate> afterAdding,
            List<Integer> bestAdditionalIndices) {
        public Report {
            afterDropping = List.copyOf(afterDropping);
            afterAdding = List.copyOf(afterAdding);
            bestAdditionalIndices = List.copyOf(bestAdditionalIndices);
        }
    }

    public static Report evaluate(Problem problem) {
        int count = problem.width() * problem.height(), frames = problem.exposures().size();
        int cases = 1 + (problem.testLossOfOne() ? frames : 0) + problem.candidateExposures().size();
        if ((long) count * (frames + 1) * cases > 32_000_000L) {
            throw new IllegalArgumentException("Work limit exceeded; use a smaller patch or candidate set");
        }
        BitSet bad = mask(problem.badSensorCells(), count);
        List<Prepared> measured = prepare(problem.exposures(), bad, count);
        List<Prepared> candidates = prepare(problem.candidateExposures(), bad, count);
        // Bound the cumulative dense rational solve work, independently of sparse connectivity.
        boolean variance = count <= 24 && (long) cases * 8 * count * count * count <= 12_000_000;
        Assessment current = measure(problem, measured, -1, null, variance);
        var dropped = new ArrayList<Quality>();
        if (problem.testLossOfOne()) {
            for (int i = 0; i < frames; i++) dropped.add(measure(problem, measured, i, null, variance).quality());
        }
        var additions = new ArrayList<Candidate>();
        var bestIndices = new ArrayList<Integer>();
        Assessment best = null;
        for (int i = 0; i < candidates.size(); i++) {
            Assessment q = measure(problem, measured, -1, candidates.get(i), variance);
            additions.add(new Candidate(i, q.quality()));
            int order = best == null ? -1 : compare(q, best);
            if (order < 0) { bestIndices.clear(); best = q; }
            if (order <= 0) bestIndices.add(i);
        }
        return new Report(current.quality(), dropped, additions, bestIndices);
    }

    private record Prepared(Exposure exposure, BitSet excluded) {}

    private static List<Prepared> prepare(List<Exposure> frames, BitSet bad, int cells) {
        var result = new ArrayList<Prepared>(frames.size());
        for (Exposure frame : frames) {
            BitSet excluded = mask(frame.excludedSensorCells(), cells);
            excluded.or(bad);
            result.add(new Prepared(frame, excluded));
        }
        return result;
    }

    private static BitSet mask(List<Integer> indices, int size) {
        BitSet mask = new BitSet(size);
        for (int i : indices) {
            if (i < 0 || i >= size) throw new IllegalArgumentException("Sensor mask index outside patch: " + i);
            mask.set(i);
        }
        return mask;
    }

    // Keep the exact result typed for candidate selection and render it at the existing public boundary.
    private record Assessment(Quality quality, Fraction contrast) {
        Assessment(int missing, int gauges, long unresolved, long observations,
                Fraction contrast, String status) {
            this(new Quality(missing, gauges, unresolved, observations,
                    contrast == null ? null : contrast.toString(), status), contrast);
        }
    }

    private static Assessment measure(Problem p, List<Prepared> exposures, int omitted, Prepared extra, boolean exact) {
        int cells = p.width() * p.height();
        var graph = new Graph(cells, exact);
        for (int i = 0; i < exposures.size(); i++) if (i != omitted) graph.add(p, exposures.get(i));
        if (extra != null) graph.add(p, extra);
        return graph.quality();
    }

    private static int compare(Assessment a, Assessment b) {
        int unresolved = Long.compare(a.quality().unresolvedSkyPairs(), b.quality().unresolvedSkyPairs());
        if (unresolved != 0) return unresolved;
        int missing = Integer.compare(a.quality().missingSkyCells(), b.quality().missingSkyCells());
        if (missing != 0) return missing;
        if (a.contrast() != null && b.contrast() != null) {
            return a.contrast().compareTo(b.contrast());
        }
        return 0;
    }

    private static final class Graph {
        private final int cells;
        private final int[] parents;
        private final boolean[] observed;
        private final int[][] laplacian;
        private long observations;

        Graph(int cells, boolean exact) {
            this.cells = cells;
            parents = new int[2 * cells];
            Arrays.fill(parents, -1);
            observed = new boolean[2 * cells];
            laplacian = exact ? new int[2 * cells][2 * cells] : null;
        }

        private int root(int id) {
            while (parents[id] >= 0) {
                int next = parents[id];
                if (parents[next] >= 0) parents[id] = parents[next];
                id = next;
            }
            return id;
        }

        private void link(int a, int b) {
            int x = root(a), y = root(b);
            if (x != y) {
                if (parents[x] > parents[y]) { int swap = x; x = y; y = swap; }
                parents[x] += parents[y];
                parents[y] = x;
            }
            observed[a] = observed[b] = true;
            observations++;
            if (laplacian != null) {
                laplacian[a][a]++; laplacian[b][b]++;
                laplacian[a][b]--; laplacian[b][a]--;
            }
        }

        void add(Problem p, Prepared frame) {
            for (int sensor = 0; sensor < cells; sensor++) {
                if (frame.excluded().get(sensor)) continue;
                long x = (long) (sensor % p.width()) + frame.exposure().dx();
                long y = (long) (sensor / p.width()) + frame.exposure().dy();
                if (p.boundary() == Boundary.PERIODIC) {
                    x = Math.floorMod(x, p.width());
                    y = Math.floorMod(y, p.height());
                }
                if (x >= 0 && y >= 0 && x < p.width() && y < p.height()) {
                    link(sensor, cells + (int) (y * p.width() + x));
                }
            }
        }

        Assessment quality() {
            int[] groupSizes = new int[parents.length];
            int missing = 0, gauges = 0;
            long unresolved = (long) cells * (cells - 1) / 2;
            for (int sky = cells; sky < 2 * cells; sky++) {
                if (!observed[sky]) { missing++; continue; }
                int group = root(sky);
                if (groupSizes[group] == 0) gauges++;
                unresolved -= groupSizes[group]++;
            }
            if (missing != 0 || gauges != 1) return new Assessment(missing, gauges, unresolved, observations, null, "UNIDENTIFIABLE");
            if (laplacian == null) return new Assessment(0, 1, 0, observations, null, "EXACT_SOLVE_LIMIT");
            int[] sky = IntStream.range(cells, 2 * cells).toArray();
            return new Assessment(0, 1, 0, observations, EffectiveResistance.maximum(laplacian, sky), "EXACT");
        }
    }
}
