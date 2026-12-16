package com.photographer.focusstack.analysis.service;

import com.photographer.focusstack.camera.service.FrameDataStore.OriginalFrame;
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

    public SeriesProcessor(StackFileProcessor files, RawDecodeBudget budget) {
        this.files = files;
        this.budget = budget;
    }

    public enum Mode { BURST, DEPTH, CONFIDENCE, REFOCUS }

    public void process(List<OriginalFrame> originals, Path output, Mode mode, int plane) throws IOException {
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
        long cost = largest + 30 * pixels + (24L << 20);
        if (pixels > 32_000_000 || cost > budget.capacityBytes()) {
            throw new IllegalArgumentException("Series exceeds the processing budget");
        }
        try (var lease = budget.acquire(cost, budget.capacityWorkers())) {
            if (mode != Mode.BURST) {
                var planes = new FocusPlanes(size.width, size.height);
                for (var input : inputs) planes.add(StackFileProcessor.read(input, lease.workers(), null));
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
