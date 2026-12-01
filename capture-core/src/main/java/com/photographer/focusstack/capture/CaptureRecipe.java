package com.photographer.focusstack.capture;

import java.util.List;

/** A bounded sequence of relative exposure/focus steps, repeated at a minimum interval. */
public record CaptureRecipe(String name, List<Step> steps, int repeats,
                            long intervalMillis, double rampEvPerRepeat, boolean preferRaw) {
    public CaptureRecipe {
        if (name == null || name.isBlank() || name.length() > 80 || steps == null
                || steps.isEmpty() || steps.size() > 31 || steps.stream().anyMatch(s -> s == null)
                || repeats < 1 || repeats > 1000 || (long) repeats * steps.size() > 1000
                || intervalMillis < 0 || intervalMillis > 3_600_000
                || (long) repeats * intervalMillis > 21_600_000
                || !Double.isFinite(rampEvPerRepeat) || Math.abs(rampEvPerRepeat) > 10) {
            throw new IllegalArgumentException("Invalid capture recipe");
        }
        steps = List.copyOf(steps);
    }

    public int totalFrames() { return repeats * steps.size(); }

    /** Negative focus means near, positive means far; magnitude is 1, 2 or 3. */
    public record Step(double evOffset, int focusStep, long settleMillis) {
        public Step {
            if (!Double.isFinite(evOffset) || Math.abs(evOffset) > 10
                    || focusStep < -3 || focusStep > 3 || settleMillis < 0 || settleMillis > 10_000) {
                throw new IllegalArgumentException("Invalid recipe step");
            }
        }
    }
}
