package com.photographer.focusstack.cr3.benchmark;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.management.ManagementFactory;
import java.util.Collection;
import java.util.List;

import org.openjdk.jmh.infra.BenchmarkParams;
import org.openjdk.jmh.infra.IterationParams;
import org.openjdk.jmh.profile.InternalProfiler;
import org.openjdk.jmh.results.AggregationPolicy;
import org.openjdk.jmh.results.IterationResult;
import org.openjdk.jmh.results.Result;
import org.openjdk.jmh.results.ScalarResult;

/** Observe the fork's own process high-water mark outside the timed import. Linux only. */
public final class ImportMemoryProfiler implements InternalProfiler {
    @Override public String getDescription() {
        return "CR3 import fork peak RSS and sampled heap occupancy";
    }

    @Override public void beforeIteration(BenchmarkParams benchmark, IterationParams iteration) {
        // VmHWM includes warmup and is never reset.
    }

    @Override public Collection<? extends Result<?>> afterIteration(
            BenchmarkParams benchmark, IterationParams iteration, IterationResult result) {
        try {
            long rss = Cr3ImportProbe.statusKb("VmHWM");
            if (rss <= 0) throw new IllegalStateException("Missing Linux VmHWM");
            long used = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();
            return List.of(new ScalarResult("peakRSS", rss, "KiB", AggregationPolicy.MAX),
                    new ScalarResult("heapUsed", used, "bytes", AggregationPolicy.MAX));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
