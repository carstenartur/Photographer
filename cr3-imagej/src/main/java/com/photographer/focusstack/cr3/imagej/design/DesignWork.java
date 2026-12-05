package com.photographer.focusstack.cr3.imagej.design;

/** A per-call work limit. Exceeding it never produces a partial optimum. */
final class DesignWork {
    private long remaining;

    DesignWork(long maximum) {
        if (maximum < 1) throw new IllegalArgumentException("Work limit must be positive");
        remaining = maximum;
    }

    void spend(long units) {
        if (Thread.currentThread().isInterrupted()) throw new IllegalStateException("Design search interrupted");
        if (units > remaining) throw new IllegalStateException("Design work limit exceeded");
        remaining -= units;
    }
}
