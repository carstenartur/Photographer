package com.photographer.focusstack.camera.recipes;

import com.photographer.focusstack.analysis.service.PortraitProcessor.Probe;
import com.photographer.focusstack.camera.recipes.CaptureRecipeService.RunRecord;
import com.photographer.focusstack.camera.recipes.PortraitSequence.Grid;
import com.photographer.focusstack.camera.recipes.PortraitSequence.Timing;
import de.regelsuche.measurement.MinimumCover;

import java.io.IOException;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.Map;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;
import java.util.function.ToDoubleFunction;
import java.util.stream.IntStream;

/** Exact search within a measured, one-direction sweep. No extrapolation to untested lens steps. */
final class PortraitPlanner {
    static final List<String> AREAS = List.of("NOSE", "LEFT_EYE", "RIGHT_EYE", "MOUTH",
            "LEFT_EAR", "RIGHT_EAR", "HAIR", "CHIN", "NECK");
    private static final int ALL = (1 << (2 * AREAS.size())) - 1;

    record Limits(long maxMillis, int maxFrames) {
        Limits {
            if (maxMillis < 100 || maxMillis > 60_000 || maxFrames < 2 || maxFrames > 24) {
                throw new IllegalArgumentException("Use 100–60000 ms and 2–24 final images");
            }
        }
    }
    record Shot(int index, int position, double evOffset, List<String> areas) {}
    record Plan(String calibrationId, String cameraId, List<Shot> shots, List<String> missing,
                long estimatedMillis, boolean ready, String reason, double baseEv, int focusStep,
                long settleMillis, int positions, List<Double> offsets, boolean deferred) {
        List<Integer> indices() { return shots.stream().map(Shot::index).toList(); }
    }

    private final Grid grid;
    private final Limits limits;
    private final int[] cover, remaining;
    private final long[][] transitions;
    private final Set<Integer> failed = new HashSet<>();
    private long shortest = Long.MAX_VALUE;
    private int chosen;
    private int count = Integer.MAX_VALUE;

    static Map<String, Double> peaks(List<Probe> probes) {
        var result = new HashMap<String, Double>();
        for (var probe : probes) {
            probe.areas().forEach((name, sample) -> result.merge(name, sample.detail(), Math::max));
        }
        return Map.copyOf(result);
    }

    PortraitPlanner(Grid grid, List<Probe> probes, List<Timing> times, Limits limits) {
        this.grid = grid;
        this.limits = limits;
        int n = grid.count();
        if (probes.size() != n || times.size() != n) throw new IllegalArgumentException("Incomplete calibration");
        cover = new int[n];
        remaining = new int[n + 1];
        transitions = new long[n][n];
        var peaks = peaks(probes);
        for (int area = 0; area < AREAS.size(); area++) {
            String name = AREAS.get(area);
            double best = peaks.getOrDefault(name, 0.);
            for (int i = 0; i < n; i++) {
                var sample = probes.get(i).areas().get(name);
                if (sample == null || !(sample.detail() >= Math.max(3, .85 * best))) continue;
                if (sample.shadows()) cover[i] |= 1 << (2 * area);
                if (sample.highlights()) cover[i] |= 2 << (2 * area);
            }
        }
        // Model the interval between shutter commands. Transfers enter this estimate only
        // on a synchronous camera. Positioning before the first shot is outside the window.
        long[] travel = new long[grid.positions()];
        for (int p = 1; p < grid.positions(); p++) {
            travel[p] = travel[p - 1] + times.get(p * grid.offsets().size()).focusMillis() + grid.settleMillis();
        }
        for (int i = n - 1; i >= 0; i--) {
            remaining[i] = remaining[i + 1] | cover[i];
            for (int j = i + 1; j < n; j++) {
                long move = travel[grid.position(j)] - travel[grid.position(i)];
                transitions[i][j] = times.get(i).captureMillis() + times.get(j).exposureMillis()
                        + (grid.position(i) == grid.position(j) ? grid.settleMillis() : move);
            }
        }
    }

    @FunctionalInterface
    interface Trial {
        List<String> unresolved(List<Integer> indices) throws IOException;
    }

    static Plan solve(RunRecord run, List<Probe> probes, Limits limits, Trial trial) throws IOException {
        var times = run.frames().stream().map(CaptureRecipeService.FrameView::timing).toList();
        var first = run.frames().getFirst();
        var grid = run.portrait().grid();
        var planner = new PortraitPlanner(grid, probes, times, limits);
        var missing = labels(ALL & ~planner.remaining[0]);
        String reason = null;
        if (!missing.isEmpty()) reason = "Missing sharp shadow or highlight detail. Check framing, focus range and EV offsets.";
        else if (!consistent(probes)) reason = "Subject position or lighting changed during calibration.";
        else {
            // Geometrically plausible coverage can still fail after local registration.
            // Try up to four distinct candidates on test pixels before arming a fresh run.
            reason = "No joint focus and exposure sequence fits these limits. Check the sweep and time budget.";
            for (int attempt = 0; attempt < 4 && planner.select(); attempt++) {
                var indices = planner.selected().stream().map(Shot::index).toList();
                missing = trial.unresolved(indices);
                if (missing.isEmpty()) {
                    reason = null;
                    break;
                }
                reason = "Test fusion left unresolved regions. Check movement, framing and focus spacing.";
                planner.failed.add(planner.chosen);
                planner.chosen = 0;
                planner.shortest = Long.MAX_VALUE;
                planner.count = Integer.MAX_VALUE;
            }
        }
        var shots = planner.selected();
        return new Plan(run.id(), run.cameraId(), shots, missing, shots.isEmpty() ? 0 : planner.shortest,
                reason == null, reason, first.acknowledgedEv() - first.evOffset(),
                grid.focusStep(), grid.settleMillis(), grid.positions(), grid.offsets(), first.timing().deferred());
    }

    private static boolean consistent(List<Probe> probes) {
        // A sweep often starts at a defocused extreme. Compare to the centre of the
        // observations so that the least certain landmarks do not define every tolerance.
        double span = median(probes, Probe::eyeSpan);
        double x = median(probes, Probe::centerX);
        double y = median(probes, Probe::centerY);
        double level = median(probes, Probe::level);
        return probes.stream().allMatch(p -> Math.abs(p.eyeSpan() / span - 1) <= .12
                && Math.hypot(p.centerX() - x, p.centerY() - y) < .35 * span
                && Math.abs(p.level() - level) < 50);
    }

    private static double median(List<Probe> probes, ToDoubleFunction<Probe> value) {
        double[] sorted = probes.stream().mapToDouble(value).sorted().toArray();
        return (sorted[sorted.length / 2] + sorted[(sorted.length - 1) / 2]) * .5;
    }

    boolean select() {
        if (remaining[0] != ALL) return false;
        // The coverage solver knows neither transition costs nor the need for distinct
        // exposures and lens positions. Use its result as a bound and a possible incumbent.
        var sets = IntStream.of(cover).mapToObj(PortraitPlanner::bits).toList();
        var lower = MinimumCover.solve(bits(ALL), sets, 10_000, false, ignored -> {});
        if (lower.status() == MinimumCover.Status.MINIMUM && lower.selected().size() > limits.maxFrames()) return false;
        int seed = 0;
        for (int i : lower.selected()) seed |= 1 << i;
        if (seed != 0) search(0, -1, 0, 0, 0, 0, 0, seed);
        search(0, -1, 0, 0, 0, 0, 0, (1 << cover.length) - 1);
        return chosen != 0;
    }

    private static BitSet bits(int mask) { return BitSet.valueOf(new long[]{mask}); }

    private void search(int next, int last, int mask, int passed, int positions, int offsets, long elapsed, int allowed) {
        int size = Integer.bitCount(mask);
        if (elapsed > limits.maxMillis() || (passed | remaining[next]) != ALL || size > count) return;
        if (passed == ALL && !failed.contains(mask) && Integer.bitCount(positions) >= 2 && Integer.bitCount(offsets) >= 2) {
            if (size < count || elapsed < shortest) {
                chosen = mask;
                shortest = elapsed;
                count = size;
            }
            return;
        }
        if (size >= limits.maxFrames() || size >= count) return;
        for (int i = next; i < cover.length; i++) {
            if (cover[i] == 0 || (allowed & (1 << i)) == 0) continue;
            search(i + 1, i, mask | (1 << i), passed | cover[i], positions | (1 << grid.position(i)),
                    offsets | (1 << (i % grid.offsets().size())),
                    elapsed + (last == -1 ? 0 : transitions[last][i]), allowed);
        }
    }

    List<Shot> selected() {
        return IntStream.range(0, cover.length).filter(i -> (chosen & (1 << i)) != 0)
                .mapToObj(i -> new Shot(i, grid.position(i), grid.ev(i), labels(cover[i]))).toList();
    }

    private static List<String> labels(int mask) {
        var result = new ArrayList<String>();
        for (int i = 0; i < AREAS.size(); i++) {
            if ((mask & (1 << (2 * i))) != 0) result.add(AREAS.get(i) + "_SHADOWS");
            if ((mask & (2 << (2 * i))) != 0) result.add(AREAS.get(i) + "_HIGHLIGHTS");
        }
        return List.copyOf(result);
    }
}
