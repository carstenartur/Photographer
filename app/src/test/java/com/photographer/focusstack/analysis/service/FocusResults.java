package com.photographer.focusstack.analysis.service;

import com.photographer.focusstack.analysis.service.FocusReview.Finding;
import com.photographer.focusstack.analysis.service.FocusReview.Vote;
import com.photographer.focusstack.analysis.service.FocusStudy.Series;
import com.photographer.focusstack.analysis.service.FocusStudy.Split;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import static com.photographer.focusstack.analysis.service.FocusReview.key;

/** Independent detail labels are the only input to the reference, including for negative controls. */
final class FocusResults {
    enum Stop { NOT_APPLICABLE, EARLY, ON_TIME, LATE, MISSED, FALSE_STOP, CORRECT_ABSTENTION, INDETERMINATE }
    enum Quality { PRESERVED, LOST_OR_ARTIFACT, INCONCLUSIVE, UNAVAILABLE }

    record Reference(Integer earliest, Integer earliestPossible, int indeterminate, int judgments) {
        Stop compare(Integer advice) {
            if (earliestPossible == null) return advice == null ? Stop.CORRECT_ABSTENTION : Stop.FALSE_STOP;
            if (advice != null && advice < earliestPossible) return Stop.EARLY;
            if (indeterminate > 0 || !earliestPossible.equals(earliest)) return Stop.INDETERMINATE;
            if (advice == null) return Stop.MISSED;
            return advice.equals(earliest) ? Stop.ON_TIME : Stop.LATE;
        }
    }

    static Reference reference(Series s, Map<String, Vote> votes) {
        int n = s.frames().size(), earliest = 0, possible = 0, unknown = 0;
        for (int d = 0; d < s.details().size(); d++) {
            int sharp = n + 1, maybe = n + 1;
            for (int i = 0; i < n; i++) {
                var vote = votes.get(key(s.id(), d, Integer.toString(i)));
                if (vote.has(Finding.SHARP)) sharp = Math.min(sharp, i + 1);
                if (!vote.has(Finding.BLURRED)) maybe = Math.min(maybe, i + 1);
                if (vote.has(Finding.INDETERMINATE)) unknown++;
            }
            earliest = Math.max(earliest, sharp);
            possible = Math.max(possible, maybe);
        }
        return new Reference(earliest > n ? null : earliest, possible > n ? null : possible,
                unknown, n * s.details().size());
    }

    record Comparison(Quality quality, List<Integer> withoutSharpSource, int indeterminate,
                      int judgments, Long observedSavingNs) {}
    record Result(String series, String subject, String condition, int iso, Reference reference, Integer advice,
                  Stop stop, int projectedExposuresSaved, String subsetStatus, Map<String, Comparison> fusion) {}
    record Summary(List<Result> series, Map<String, Counts> groups, Map<String, Vote> fusionLabels) {}

    static Result result(Series s, FocusReplay.Run run, Map<String, Vote> source, Map<String, Vote> fusion) {
        var ref = reference(s, source);
        Stop stop = ref.compare(run.advice());
        boolean safe = (stop == Stop.ON_TIME || stop == Stop.LATE) && ref.indeterminate == 0;
        var comparisons = new TreeMap<String, Comparison>();
        if (fusion != null) {
            for (String name : List.of("full", "prefix", "greedy", "selected", "fiji")) {
                if (name.equals("fiji") && !s.fiji()) continue;
                var workflow = run.workflows().get(name);
                if (workflow == null && !name.equals("fiji")) {
                    comparisons.put(name, new Comparison(Quality.UNAVAILABLE, List.of(), 0, 0, null));
                    continue;
                }
                List<Integer> frames = workflow == null ? run.workflows().get("full").frames() : workflow.frames();
                var missing = new ArrayList<Integer>();
                int unknown = 0;
                boolean defect = false;
                for (int d = 0; d < s.details().size(); d++) {
                    int detail = d;
                    if (frames.stream().noneMatch(i -> source.get(key(s.id(), detail, i.toString())).has(Finding.SHARP))) {
                        missing.add(d);
                    }
                    var vote = fusion.get(key(s.id(), d, name));
                    if (vote.has(Finding.INDETERMINATE)) unknown++;
                    else if (!vote.has(Finding.OK)) defect = true;
                }
                boolean inadequate = ref.earliest == null || ref.indeterminate != 0 || unknown > 0
                        || (name.equals("full") ? defect : comparisons.get("full").quality != Quality.PRESERVED);
                Quality quality = inadequate ? Quality.INCONCLUSIVE
                        : defect || !missing.isEmpty() ? Quality.LOST_OR_ARTIFACT : Quality.PRESERVED;
                Long saving = workflow == null || name.equals("full") ? null
                        : run.workflows().get("full").medianTotalNs() - workflow.medianTotalNs();
                comparisons.put(name, new Comparison(quality, missing, unknown, s.details().size(), saving));
            }
        }
        return new Result(s.id(), s.subject(), s.condition(), s.capture().iso(), ref, run.advice(), stop,
                safe ? s.frames().size() - run.advice() : 0, run.prefixes().getLast().subsetStatus(), comparisons);
    }

    static Summary summarize(FocusStudy study, Split split, Map<String, FocusReplay.Run> runs,
                             Map<String, Vote> source, Map<String, Vote> fusion) {
        var results = new ArrayList<Result>();
        var groups = new TreeMap<String, Counts>();
        for (Series s : study.series()) {
            if (s.split() != split) continue;
            Result r = result(s, runs.get(s.id()), source, fusion);
            results.add(r);
            for (String group : List.of("all", "subject/" + r.subject, "condition/" + r.condition,
                    "condition/" + r.condition + "/ISO-" + r.iso)) {
                groups.computeIfAbsent(group, k -> new Counts()).add(r, s.frames().size());
            }
        }
        return new Summary(results, groups, fusion);
    }

    static final class Counts {
        public final Set<String> subjects = new TreeSet<>();
        public int series, complete, incomplete, uncertainReference, sourceJudgments, indeterminateSources;
        public int projectedExposuresSaved, eligibleExposures;
        public final Map<Stop, Integer> stops = new TreeMap<>();
        public final Map<String, Integer> subsetStatus = new TreeMap<>();
        public final Map<String, WorkflowCounts> workflows = new TreeMap<>();

        void add(Result r, int frames) {
            series++;
            subjects.add(r.subject);
            if (r.reference.earliestPossible == null) incomplete++;
            else if (r.reference.earliest == null || r.reference.indeterminate > 0) uncertainReference++;
            else {
                complete++;
                eligibleExposures += frames;
                projectedExposuresSaved += r.projectedExposuresSaved;
            }
            sourceJudgments += r.reference.judgments;
            indeterminateSources += r.reference.indeterminate;
            stops.merge(r.stop, 1, Integer::sum);
            subsetStatus.merge(r.subsetStatus, 1, Integer::sum);
            r.fusion.forEach((name, c) -> workflows.computeIfAbsent(name, k -> new WorkflowCounts()).add(c));
        }
    }

    static final class WorkflowCounts {
        public int series, evaluable, judgments, indeterminate, fasterAndPreserved;
        public final Map<Quality, Integer> quality = new TreeMap<>();

        void add(Comparison c) {
            series++;
            judgments += c.judgments;
            indeterminate += c.indeterminate;
            quality.merge(c.quality, 1, Integer::sum);
            if (c.quality == Quality.PRESERVED || c.quality == Quality.LOST_OR_ARTIFACT) evaluable++;
            if (c.quality == Quality.PRESERVED && c.observedSavingNs != null && c.observedSavingNs > 0) {
                fasterAndPreserved++;
            }
        }
    }
}
