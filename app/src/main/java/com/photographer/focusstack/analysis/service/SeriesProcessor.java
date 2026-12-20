package com.photographer.focusstack.analysis.service;

import com.photographer.focusstack.camera.service.FrameDataStore.OriginalFrame;
import com.photographer.focusstack.cr3.processing.OpticalCorrection;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.imageio.ImageIO;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

@Service
public final class SeriesProcessor {
    private final StackFileProcessor files;
    private final RawDecodeBudget budget;
    private final boolean multiscaleDepth;
    private final boolean smoothDepth;
    private final boolean registerDepth;

    public SeriesProcessor(StackFileProcessor files, RawDecodeBudget budget) {
        this(files, budget, true, false, true);
    }

    @Autowired
    public SeriesProcessor(StackFileProcessor files, RawDecodeBudget budget,
            @Value("${focusstack.processing.depth.multiscale:true}") boolean multiscaleDepth,
            @Value("${focusstack.processing.depth.smoothing:false}") boolean smoothDepth,
            @Value("${focusstack.processing.depth.registration:true}") boolean registerDepth) {
        this.files = files;
        this.budget = budget;
        this.multiscaleDepth = multiscaleDepth;
        this.smoothDepth = smoothDepth;
        this.registerDepth = registerDepth;
    }

    public enum Mode { BURST, DEPTH, CONFIDENCE, REFOCUS }

    public void process(List<OriginalFrame> originals, Path output, Mode mode, int plane) throws IOException {
        process(originals, output, mode, plane, null);
    }

    public record CalibrationInput(String profile, List<Double> metres, Double errorMetres) {
        MetricDepth.Calibration checked() {
            if (profile == null || metres == null || metres.stream().anyMatch(java.util.Objects::isNull) || errorMetres == null) {
                throw new IllegalArgumentException("Provide profile, distances and calibration error");
            }
            return new MetricDepth.Calibration(profile, metres, errorMetres);
        }
    }

    public record MetricRequest(CalibrationInput calibration, String captureProfile, Double planeError) {}

    public void process(List<OriginalFrame> originals, Path output, Mode mode, int plane, MetricRequest metric)
            throws IOException {
        if (metric != null && (mode != Mode.DEPTH || metric.calibration() == null
                || metric.planeError() == null || metric.calibration().checked().metres().size() != originals.size()
                || !metric.calibration().profile().equals(metric.captureProfile())
                || !Double.isFinite(metric.planeError()) || metric.planeError() < 0)) {
            throw new IllegalArgumentException("Match profile and frame count to calibration");
        }
        if (originals.size() < 2 || originals.size() > 48 || plane < 1 || plane > originals.size()) {
            throw new IllegalArgumentException("Check series length and selected frame");
        }
        var inputs = new ArrayList<StackFileProcessor.Input>();
        long largest = 0;
        for (var frame : originals) {
            var input = files.inspect(frame, true);
            if (!inputs.isEmpty() && (!input.size().equals(inputs.getFirst().size())
                    || input.source() != inputs.getFirst().source())) {
                throw new IllegalArgumentException("Use matching dimensions and source types");
            }
            inputs.add(input);
            largest = Math.max(largest, input.estimatedBytes());
        }
        var size = inputs.getFirst().size();
        long pixels = (long) size.width * size.height;
        if (size.width < 1 || size.height < 1 || pixels > 32_000_000) {
            throw new IllegalArgumentException("Series exceeds the processing budget");
        }
        if (mode != Mode.BURST && inputs.getFirst().source() == StackFileProcessor.Source.RAW) {
            // inspect() estimates packed RGB8. RGB16 also needs native Bayer samples,
            // wider development rows and the existing optical remap's shared tables/scratch.
            largest += 4 * pixels + 40L * (Math.max(size.width, size.height) + 2L) * budget.capacityWorkers()
                    + OpticalCorrection.estimatedWorkspaceBytes(size.width, size.height, 16, budget.capacityWorkers());
        }
        long workspace = mode == Mode.BURST ? 30 * pixels : FocusPlanes.workingBytes(size.width, size.height);
        if (metric != null) workspace += 32L * pixels;
        long cost = largest + workspace + (24L << 20);
        if (cost > budget.capacityBytes()) {
            throw new IllegalArgumentException("Series exceeds the processing budget");
        }
        try (var lease = budget.acquire(cost, budget.capacityWorkers())) {
            if (mode != Mode.BURST) {
                var planes = new FocusPlanes(size.width, size.height, multiscaleDepth, smoothDepth, registerDepth);
                for (var input : inputs) planes.add(StackFileProcessor.read(input, lease.workers(), null, true));
                if (metric != null) {
                    var map = planes.metricDepth(metric.calibration().checked(), metric.captureProfile(), metric.planeError());
                    try (var stream = new java.util.zip.GZIPOutputStream(java.nio.file.Files.newOutputStream(output), 65536);
                         var writer = new java.io.BufferedWriter(new java.io.OutputStreamWriter(stream,
                                 java.nio.charset.StandardCharsets.UTF_8))) {
                        writer.write("x,y,z_m,lower_m,upper_m\n");
                        for (int i = 0; i < map.z().length; i++) {
                            writer.write(i % map.width() + "," + i / map.width() + "," + map.z()[i] + ","
                                    + map.lower()[i] + "," + map.upper()[i] + "\n");
                        }
                    }
                    return;
                }
                if (!ImageIO.write(planes.render(mode, plane), "PNG", output.toFile())) throw new IOException("Missing PNG writer");
                return;
            }
            var burst = new BurstAverage(StackFileProcessor.read(inputs.getFirst(), lease.workers(), null, true));
            for (int i = 1; i < inputs.size(); i++) {
                burst.add(StackFileProcessor.read(inputs.get(i), lease.workers(), null, true));
            }
            if (!ImageIO.write(burst.finish(), "PNG", output.toFile())) throw new IOException("Missing PNG writer");
        }
    }
}
