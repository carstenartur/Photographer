package com.photographer.focusstack.analysis.service;

import com.photographer.focusstack.analysis.service.FocusBenchmarkPlan.Label;
import com.photographer.focusstack.analysis.service.FocusDecisions.Assessment;
import com.photographer.focusstack.analysis.service.FocusDecisions.Decision;
import com.photographer.focusstack.camera.service.FrameDataStore.OriginalFrame;
import com.photographer.focusstack.cr3.decode.Cr3DecodeOptions;
import de.regelsuche.measurement.MinimumCover;
import java.awt.image.BufferedImage;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import javax.imageio.ImageIO;

import static com.photographer.focusstack.analysis.service.FocusStudy.require;

/** Long-stack comparison on disk. Neither multipart uploads nor camera commands enter this path. */
final class FocusBenchmark {
    record Fusion(List<Integer> frames, List<Long> trialsNs, long medianNs, String pngSha256,
                  List<Integer> missingDetails, List<Integer> uncertainDetails, List<Double> signedContrast,
                  List<Double> meanAbsLumaDifferenceFromFull, List<Double> medianAbsDiagonal) {}
    record Method(Decision decision, Assessment assessment, List<Long> analysisNs, long medianAnalysisNs,
                  Map<String, String> outputs) {}
    record Report(String planSha256, List<String> cropSha256, String java, String imageJ, String solverSha256,
                  String rawOptions, String os, int cpus, long maxHeapBytes, Long processPeakRssBytes,
                  long verifyDevelopAndCacheNs, double tileThreshold, Map<String, Method> methods,
                  Map<String, Fusion> fusions) {}

    private final FocusBenchmarkPlan plan;
    private final Path output;
    private final Path images;
    private final Map<List<Integer>, String> selections = new LinkedHashMap<>();

    private FocusBenchmark(FocusBenchmarkPlan plan, Path output) throws Exception {
        this.plan = plan;
        this.output = output;
        images = Files.createDirectory(output.resolve("frames"));
    }

    static Path demo(Path root) throws Exception {
        Path dir = Files.createTempDirectory(Files.createDirectories(root), "benchmark-");
        for (String id : List.of("complete", "incomplete")) {
            Path input = dir.resolve(id);
            var plan = FocusBenchmarkPlan.synthetic(input, id.equals("complete"));
            FocusPilot.write(input.resolve("plan.json"), plan);
            run(input.resolve("plan.json"));
        }
        return dir;
    }

    static Path run(Path source) throws Exception {
        source = source.toAbsolutePath();
        var plan = FocusPilot.read(source, FocusBenchmarkPlan.class);
        Path output = Files.createTempDirectory(source.getParent(), "comparison-");
        return run(plan, source.getParent(), output, false);
    }

    static Path run(FocusBenchmarkPlan plan, Path inputs, Path output, boolean compareModes) throws Exception {
        System.out.println("Focus benchmark output " + output);
        var benchmark = new FocusBenchmark(plan, output);
        FocusPilot.write(output.resolve("plan.json"), plan);
        long start = System.nanoTime();
        var hashes = plan.develop(inputs, benchmark.images);
        long elapsed = System.nanoTime() - start;
        benchmark.compare(hashes, elapsed, compareModes);
        return output;
    }

    record RawReport(String planSha256, String java, int workers, long maxHeapBytes, long budgetBytes,
                     int frames, int adjustedFrames, List<Long> trialsNs, long medianNs,
                     Long processPeakRssBytes, String pngSha256, boolean vectorBlend,
                     RawCost warmupCost, List<RawCost> trialCosts) {}

    /** Process-wide counters include the worker threads that terminate during the merge. */
    record RawCost(Long cpuNs, Long allocatedBytes) {
        static RawCost current() {
            long cpu = ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.OperatingSystemMXBean os
                    ? os.getProcessCpuTime() : -1;
            long bytes = ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean threads
                    && threads.isThreadAllocatedMemorySupported() && threads.isThreadAllocatedMemoryEnabled()
                    ? threads.getTotalThreadAllocatedBytes() : -1;
            return new RawCost(cpu < 0 ? null : cpu, bytes < 0 ? null : bytes);
        }

        RawCost since(RawCost start) {
            return new RawCost(delta(cpuNs, start.cpuNs), delta(allocatedBytes, start.allocatedBytes));
        }

        private static Long delta(Long end, Long start) {
            return start == null || end == null || end < start ? null : end - start;
        }
    }

    /** Replay whole files in plan order. Verify the originals once, before the warmup. */
    static Path fullRaw(Path source) throws Exception {
        source = source.toAbsolutePath();
        var plan = FocusPilot.read(source, FocusBenchmarkPlan.class);
        var originals = new ArrayList<OriginalFrame>();
        for (var input : plan.frames()) {
            Path path = source.getParent().resolve(input.file());
            require(input.frame().raw(), "Full RAW replay requires CR3 originals");
            require(FocusStudy.hash(path).equals(input.sha256()), "Changed file: " + input.file());
            originals.add(new OriginalFrame(path.getFileName().toString(), path));
        }
        var budget = new RawDecodeBudget(0, 0);
        var processor = new StackFileProcessor(budget);
        var times = new ArrayList<Long>();
        var costs = new ArrayList<RawCost>();
        var digest = MessageDigest.getInstance("SHA-256");
        String expected = null;
        int adjusted = 0;
        for (int pass = 0; pass <= plan.trials(); pass++) {
            var before = RawCost.current();
            long start = System.nanoTime();
            var result = processor.merge(originals, FocusFusion.ADAPTIVE);
            long elapsed = System.nanoTime() - start;
            costs.add(RawCost.current().since(before));
            require(result.source() == StackFileProcessor.Source.RAW && result.frameCount() == originals.size(),
                    "A frame was skipped or developed from a preview");
            String hash = HexFormat.of().formatHex(digest.digest(result.png()));
            if (pass == 0) {
                expected = hash;
                adjusted = result.adjustedFrames();
            } else {
                require(hash.equals(expected) && adjusted == result.adjustedFrames(), "Unstable RAW replay");
                times.add(elapsed);
            }
        }
        var report = new RawReport(FocusStudy.hash(source), Runtime.version().toString(), budget.capacityWorkers(),
                Runtime.getRuntime().maxMemory(), budget.capacityBytes(), originals.size(), adjusted,
                times, median(times), rss(), expected, FocusGradients.INSTANCE.blend() != null,
                costs.getFirst(), costs.subList(1, costs.size()));
        Path output = Files.createTempDirectory(source.getParent(), "full-raw-");
        FocusPilot.write(output.resolve("report.json"), report);
        return output;
    }

    private void compare(List<String> hashes, long developmentNs, boolean compareModes) throws Exception {
        var baseline = new FocusScan().measure(plan, images);
        FocusPilot.write(output.resolve("curves.json"), baseline.scores());
        FocusPilot.write(output.resolve("source-diagonal.json"), baseline.diagonal());
        var times = new TreeMap<String, List<Long>>();
        baseline.decisions().keySet().forEach(name -> times.put(name, new ArrayList<>()));
        for (int i = 0; i < plan.trials(); i++) {
            var trial = new FocusScan().measure(plan, images);
            require(baseline.decisions().equals(trial.decisions()), "Unstable frame selection");
            trial.analysisNs().forEach((name, ns) -> times.get(name).add(ns));
        }
        var methods = new TreeMap<String, Method>();
        selections.put(FocusDecisions.all(plan.frames().size()), "full");
        for (var entry : baseline.decisions().entrySet()) {
            Decision d = entry.getValue();
            String key = entry.getKey();
            var outputs = new TreeMap<String, String>();
            register(outputs, "prefix", d.prefix());
            register(outputs, "greedy", d.greedy());
            register(outputs, "selected", d.selected());
            Assessment assessment = FocusDecisions.assess(plan, d);
            if (key.equals("SML_BRACKET")) {
                assessment = new Assessment(assessment.reference(), FocusResults.Stop.NOT_APPLICABLE, null);
            } else if (compareModes) {
                // A public position index is not evidence of physical acquisition order.
                assessment = new Assessment(assessment.reference(), assessment.stop(), null);
            }
            methods.put(key, new Method(d, assessment, times.get(key),
                    median(times.get(key)), outputs));
        }
        FocusPilot.write(output.resolve("methods.json"), methods);
        var fusions = fuse(methods, compareModes);
        for (int i = 0; i < hashes.size(); i++) {
            require(hashes.get(i).equals(FocusStudy.hash(FocusBenchmarkPlan.image(images, i))), "Crop changed");
        }
        var runtime = Runtime.getRuntime();
        Path jar = Path.of(MinimumCover.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        var report = new Report(FocusStudy.hash(output.resolve("plan.json")), hashes, Runtime.version().toString(),
                ij.IJ.getVersion(), FocusStudy.hash(jar), Cr3DecodeOptions.rawProcessed().toString(),
                System.getProperty("os.name") + " " + System.getProperty("os.arch"), runtime.availableProcessors(),
                runtime.maxMemory(), rss(), developmentNs, FocusScan.THRESHOLD, methods, fusions);
        FocusPilot.write(output.resolve("report.json"), report);
        summary(report);
    }

    /** Match selection and fusion trials by index. Full-sweep selection cannot save a shutter release. */
    private void summary(Report report) throws Exception {
        try (var csv = Files.newBufferedWriter(output.resolve("summary.csv"))) {
            csv.write("method,sampled,adviceCount,lastAdvisedIndex,stop,projectedExposuresSaved,status,"
                    + "selectedCount,selectedMissing,selectedUnknown,analysisMedianNs,selectedMergeMedianNs,"
                    + "selectedTotalMedianNs,fullMergeMedianNs,processingSavingNs\n");
            long full = report.fusions.get("full").medianNs;
            for (var entry : report.methods.entrySet()) {
                Method method = entry.getValue();
                Decision d = method.decision;
                var assessment = method.assessment;
                var prefix = d.prefix();
                csv.write(String.join(",", entry.getKey(), Integer.toString(d.observed().size()),
                        field(d.advice()), prefix.isEmpty() ? "" : field(prefix.getLast()),
                        assessment.stop().name(), field(assessment.projectedExposuresSaved()), d.status()));
                if (d.selected().isEmpty()) {
                    csv.write(",,,," + method.medianAnalysisNs + ",,," + full + ",\n");
                } else {
                    Fusion fusion = report.fusions.get(method.outputs.get("selected"));
                    long total = selectedTotal(method, fusion);
                    csv.write("," + d.selected().size() + "," + fusion.missingDetails.size() + ","
                            + fusion.uncertainDetails.size() + "," + method.medianAnalysisNs + ","
                            + fusion.medianNs + "," + total + "," + full + "," + (full - total) + "\n");
                }
            }
        }
    }

    private static String field(Integer value) {
        return value == null ? "" : value.toString();
    }

    private void register(Map<String, String> outputs, String variant, List<Integer> frames) {
        if (!frames.isEmpty()) outputs.put(variant, selections.computeIfAbsent(frames, f -> "merge-" + selections.size()));
    }

    static long selectedTotal(Method method, Fusion fusion) {
        require(method.decision.selected().equals(fusion.frames) && method.analysisNs.size() == fusion.trialsNs.size(),
                "Cannot pair different selections or trial counts");
        var paired = new ArrayList<Long>();
        for (int i = 0; i < method.analysisNs.size(); i++) {
            paired.add(method.analysisNs.get(i) + fusion.trialsNs.get(i));
        }
        return median(paired);
    }

    private Map<String, Fusion> fuse(Map<String, Method> methods, boolean compareModes) throws Exception {
        var jobs = new LinkedHashMap<String, List<Integer>>();
        selections.forEach((frames, name) -> jobs.put(name, frames));
        jobs.put("pyramid", jobs.get("full"));
        var modes = new TreeMap<String, FocusFusion>();
        if (compareModes) {
            for (var mode : List.of(FocusFusion.REGIONAL, FocusFusion.ADAPTIVE)) {
                for (String selection : List.of("full", "SML", "SML_BRACKET")) {
                    var indices = selection.equals("full") ? jobs.get("full")
                            : methods.get(selection).decision.selected();
                    if (indices.isEmpty()) continue;
                    String name = mode.name() + "-" + selection;
                    jobs.put(name, indices);
                    modes.put(name, mode);
                }
            }
        }
        var durations = new TreeMap<String, List<Long>>();
        var order = new ArrayList<>(jobs.keySet());
        for (String name : order) {
            durations.put(name, new ArrayList<>());
            modes.putIfAbsent(name, FocusFusion.PIXEL);
            Files.write(output.resolve(name + ".png"), merge(jobs.get(name), name.equals("pyramid"), modes.get(name)));
        }
        for (int trial = 0; trial < plan.trials(); trial++) {
            Collections.rotate(order, 1);
            for (String name : order) {
                long start = System.nanoTime();
                byte[] result = merge(jobs.get(name), name.equals("pyramid"), modes.get(name));
                durations.get(name).add(System.nanoTime() - start);
                require(Arrays.equals(result, Files.readAllBytes(output.resolve(name + ".png"))), "Unstable merge");
            }
        }
        var fusions = new TreeMap<String, Fusion>();
        var references = new EnumMap<FocusFusion, BufferedImage>(FocusFusion.class);
        for (var mode : new HashSet<>(modes.values())) {
            String name = mode == FocusFusion.PIXEL ? "full" : mode.name() + "-full";
            references.put(mode, ImageIO.read(output.resolve(name + ".png").toFile()));
        }
        for (var entry : jobs.entrySet()) {
            String name = entry.getKey();
            Path path = output.resolve(name + ".png");
            fusions.put(name, compareFusion(entry.getValue(), path, durations.get(name), references.get(modes.get(name))));
        }
        return fusions;
    }

    private byte[] merge(List<Integer> frames, boolean multiScale, FocusFusion mode) throws Exception {
        var pyramid = multiScale ? new FocusPyramid(plan.crop().width(), plan.crop().height()) : null;
        FocusFusion.Accumulator merger = null;
        for (int index : frames) {
            BufferedImage image = ImageIO.read(FocusBenchmarkPlan.image(images, index).toFile());
            if (multiScale) pyramid.add(image);
            else {
                if (merger == null) merger = mode.accumulator(image);
                merger.add(image);
            }
        }
        return FocusReplay.png(multiScale ? pyramid.image() : merger.image());
    }

    private Fusion compareFusion(List<Integer> frames, Path file, List<Long> times, BufferedImage full) throws Exception {
        var missing = new ArrayList<Integer>();
        var unknown = new ArrayList<Integer>();
        var contrast = new ArrayList<Double>();
        var differences = new ArrayList<Double>();
        var diagonal = new ArrayList<Double>();
        var image = ImageIO.read(file.toFile());
        for (int d = 0; d < plan.regions().size(); d++) {
            if (plan.labels() != null) {
                var row = plan.labels().get(d);
                if (frames.stream().noneMatch(i -> row.get(i) == Label.SHARP)) {
                    if (frames.stream().anyMatch(i -> row.get(i) == Label.INDETERMINATE)) unknown.add(d);
                    else missing.add(d);
                }
            } else unknown.add(d);
            var box = plan.regions().get(d);
            if (plan.targets() != null) {
                var detail = new FocusStudy.Detail("contrast", box, plan.targets().get(d));
                contrast.add(detail.contrast(box.extract(image)));
            }
            double[][] a = FocusMeasures.luma(full, box), b = FocusMeasures.luma(image, box);
            diagonal.add(FocusMeasures.diagonal(b));
            double diff = 0;
            for (int y = 0; y < a.length; y++) {
                for (int x = 0; x < a[y].length; x++) diff += Math.abs(a[y][x] - b[y][x]);
            }
            differences.add(diff / box.width() / box.height());
        }
        return new Fusion(frames, times, median(times), FocusStudy.hash(file), missing, unknown, contrast, differences, diagonal);
    }

    private static long median(List<Long> values) {
        return values.stream().mapToLong(Long::longValue).sorted().toArray()[values.size() / 2];
    }

    // Linux high-water mark covers the entire fork including native libraries, threads and RAW development.
    private static Long rss() throws Exception {
        Path status = Path.of("/proc/self/status");
        if (!Files.isReadable(status)) return null;
        for (String line : Files.readAllLines(status)) {
            if (line.startsWith("VmHWM:")) return Long.parseLong(line.split("\\s+")[1]) * 1024;
        }
        return null;
    }
}
