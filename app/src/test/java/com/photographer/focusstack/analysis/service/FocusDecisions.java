package com.photographer.focusstack.analysis.service;

import com.photographer.focusstack.analysis.service.FocusBenchmarkPlan.Label;
import com.photographer.focusstack.analysis.service.FocusResults.Reference;
import com.photographer.focusstack.analysis.service.FocusResults.Stop;
import com.photographer.focusstack.camera.strategy.AdaptiveStepStrategy;
import com.photographer.focusstack.common.analysis.AnalysisResult;
import de.regelsuche.measurement.MinimumCover;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.stream.IntStream;

/** Chronological advice and retrospective subset choice have separate evidence and costs. */
final class FocusDecisions {
    record Decision(List<Integer> observed, Integer advice, String status, List<Integer> greedy,
                    List<Integer> selected, List<Integer> peaks) {
        List<Integer> prefix() {
            return advice == null ? List.of() : observed.subList(0, advice);
        }
    }

    static List<Integer> all(int count) {
        return IntStream.range(0, count).boxed().toList();
    }

    static Decision cover(int count, List<BitSet> passes, List<Integer> observed, Integer advice, List<Integer> peaks) {
        var required = new BitSet();
        required.set(0, count);
        var result = MinimumCover.solve(required, passes, 10_000, false, units -> {});
        return new Decision(observed, advice, result.status().name(),
                result.greedy().stream().map(observed::get).sorted().toList(),
                result.selected().stream().map(observed::get).sorted().toList(), peaks);
    }

    static Decision tiles(int count, List<BitSet> passes) {
        var covered = new BitSet();
        Integer advice = null;
        for (int i = 0; i < passes.size(); i++) {
            covered.or(passes.get(i));
            if (covered.cardinality() == count) {
                advice = i + 1;
                break;
            }
        }
        return cover(count, passes, all(passes.size()), advice, List.of());
    }

    // Track the best peak so far. A higher peak resets the confirmation, even after a local maximum.
    private static final class Peak {
        double low = Double.POSITIVE_INFINITY;
        double high = -1;
        double base;
        int index;
        int below;

        void accept(double score, int position) {
            low = Math.min(low, score);
            if (score > high) {
                high = score;
                base = low;
                index = position;
                below = 0;
            } else {
                below = score < cutoff() ? below + 1 : 0;
            }
        }

        boolean prominent() {
            return high - base >= Math.max(.25, .20 * base);
        }

        double cutoff() {
            return high - .1 * (high - base);
        }
    }

    enum Sampling { EVERY, STRIDE_FOUR, ADAPTIVE }

    /** Access only the chosen row before computing the next step. Prefix is frozen on first advice. */
    static Decision curves(double[][] scores, Sampling sampling) {
        int n = scores[0].length;
        var peaks = new Peak[n];
        for (int i = 0; i < n; i++) peaks[i] = new Peak();
        var observed = new ArrayList<Integer>();
        var strategy = new AdaptiveStepStrategy();
        var history = new ArrayList<AnalysisResult>();
        Integer advice = null;
        for (int pos = 0; ; ) {
            observed.add(pos);
            double mean = 0;
            boolean ready = true;
            for (int d = 0; d < n; d++) {
                double score = scores[pos][d];
                peaks[d].accept(score, pos);
                mean += score / n;
                ready &= peaks[d].prominent() && peaks[d].below >= 2;
            }
            if (ready && advice == null) advice = observed.size();
            if (pos == scores.length - 1) break;
            int step = switch (sampling) {
                case EVERY -> 1;
                case STRIDE_FOUR -> 4;
                case ADAPTIVE -> {
                    history.add(new AnalysisResult(Integer.toString(pos), mean, 0, false, 0, 0, true));
                    yield strategy.nextStepSize(history, 4);
                }
            };
            pos = Math.min(pos + step, scores.length - 1);
        }

        // Retrospective only. No final maximum or selected subset enters the stop decision.
        var passes = new ArrayList<BitSet>();
        for (int pos : observed) {
            var set = new BitSet();
            for (int d = 0; d < n; d++) {
                if (peaks[d].prominent() && scores[pos][d] >= peaks[d].cutoff()) set.set(d);
            }
            passes.add(set);
        }
        return cover(n, passes, observed, advice, java.util.Arrays.stream(peaks).map(p -> p.index).toList());
    }

    /**
     * Retrospective only. The first or last sampled position may already be the best.
     * Retain immediate neighbours of every tied maximum to tolerate peak quantisation.
     * Abstain for the entire stack if any region has too little modulation.
     */
    static Decision bracket(double[][] scores) {
        var retained = new BitSet();
        var peaks = new ArrayList<Integer>();
        var observed = all(scores.length);
        for (int d = 0; d < scores[0].length; d++) {
            double low = Double.POSITIVE_INFINITY, high = 0;
            for (double[] row : scores) {
                low = Math.min(low, row[d]);
                high = Math.max(high, row[d]);
            }
            if (high - low < Math.max(.25, .20 * low)) {
                return new Decision(observed, null, "UNCOVERED", List.of(), List.of(), List.of());
            }
            int first = -1;
            for (int i = 0; i < scores.length; i++) {
                if (scores[i][d] == high) {
                    if (first < 0) first = i;
                    retained.set(Math.max(0, i - 1), Math.min(scores.length, i + 2));
                }
            }
            peaks.add(first);
        }
        return new Decision(observed, null, "BRACKETED", List.of(), retained.stream().boxed().toList(), peaks);
    }

    static Reference reference(List<List<Label>> labels, List<Integer> observed) {
        int n = observed.size(), earliest = 0, possible = 0, unknown = 0;
        for (var row : labels) {
            int sharp = n + 1, maybe = n + 1;
            for (int i = 0; i < n; i++) {
                var label = row.get(observed.get(i));
                if (label == Label.SHARP) sharp = Math.min(sharp, i + 1);
                if (label != Label.BLURRED) maybe = Math.min(maybe, i + 1);
                if (label == Label.INDETERMINATE) unknown++;
            }
            earliest = Math.max(earliest, sharp);
            possible = Math.max(possible, maybe);
        }
        return new Reference(earliest > n ? null : earliest, possible > n ? null : possible, unknown, n * labels.size());
    }

    record Assessment(Reference reference, Stop stop, Integer projectedExposuresSaved) {}

    static Assessment assess(FocusBenchmarkPlan plan, Decision decision) {
        if (plan.labels() == null) return new Assessment(null, Stop.INDETERMINATE, null);
        var ref = reference(plan.labels(), decision.observed());
        Stop stop = ref.compare(decision.advice());
        boolean safe = (stop == Stop.ON_TIME || stop == Stop.LATE) && ref.indeterminate() == 0;
        return new Assessment(ref, stop, safe ? plan.frames().size() - decision.advice() : 0);
    }
}
