package com.photographer.focusstack.camera.recipes;

import com.photographer.focusstack.analysis.service.PortraitProcessor.Format;
import com.photographer.focusstack.capture.CaptureRecipe;
import com.photographer.focusstack.capture.ExposureSequence;
import com.photographer.focusstack.capture.RecipeCaptureService;
import com.photographer.focusstack.common.camera.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.BiConsumer;
import java.util.stream.IntStream;

/** Only the server creates a sequence. Indices always address the original calibration grid. */
final class PortraitSequence {
    record Grid(int positions, int focusStep, List<Double> offsets, long settleMillis) {
        Grid {
            if (positions < 2 || positions > 8 || focusStep == 0 || focusStep < -3 || focusStep > 3
                    || settleMillis < 0 || settleMillis > 2000 || offsets == null
                    || offsets.size() < 2 || offsets.size() > 4 || offsets.size() * positions > 24
                    || offsets.stream().anyMatch(v -> v == null || !Double.isFinite(v) || Math.abs(v) > 10)
                    || offsets.stream().noneMatch(v -> v == 0)) {
                throw new IllegalArgumentException("Use 2–8 positions, 2–4 EV offsets including zero and at most 24 tests");
            }
            offsets = List.copyOf(offsets);
            for (int i = 0; i < offsets.size(); i++) {
                for (int j = 0; j < i; j++) {
                    if (ExposureCompensationState.matches(offsets.get(i), offsets.get(j))) {
                        throw new IllegalArgumentException("Use distinct exposure offsets");
                    }
                }
            }
        }
        int count() { return positions * offsets.size(); }
        int position(int index) { return index / offsets.size(); }
        double ev(int index) { return offsets.get(index % offsets.size()); }
    }

    record Spec(Grid grid, String calibrationId, List<Integer> indices, long maxMillis,
                Double baseEv, String cameraKey, Boolean deferred, PortraitPreview preview,
                Map<String, Double> expectedPeaks, Format format) {
        static Spec calibration(Grid grid) {
            return new Spec(grid, null, IntStream.range(0, grid.count()).boxed().toList(), 0, null, null, null, null, Map.of(), null);
        }
        boolean testing() { return calibrationId == null; }

        // The recipe view contains one row per shutter. Only the indexed grid specifies how
        // many repeated drive commands precede each shutter. Never replay this view as a recipe.
        CaptureRecipe recipe() {
            var steps = new ArrayList<CaptureRecipe.Step>();
            int position = 0;
            for (int i : indices) {
                steps.add(new CaptureRecipe.Step(grid.ev(i), grid.position(i) == position ? 0 : grid.focusStep(),
                        grid.settleMillis()));
                position = grid.position(i);
            }
            return new CaptureRecipe(testing() ? "Portrait calibration" : "Portrait final", steps, 1, 0, 0, true);
        }
    }

    record Timing(int gridIndex, int focusPosition, int driveCommands, long focusMillis, long exposureMillis, long captureMillis,
                  long triggerOffsetMillis, boolean deferred, PortraitPreview preview) {}

    static final class Stopped extends RuntimeException {
        Stopped(String reason) { super(reason); }
    }

    private final Spec spec;
    private final BooleanSupplier cancelled;
    private final BiConsumer<RecipeCaptureService.Frame, Timing> sink;
    private final List<Timing> timings = new ArrayList<>();
    private long started;
    private int position, received;
    private PortraitPreview preview;

    PortraitSequence(Spec spec, BooleanSupplier cancelled, BiConsumer<RecipeCaptureService.Frame, Timing> sink) {
        this.spec = spec;
        this.cancelled = cancelled;
        this.sink = sink;
    }

    void execute(CameraBackend camera) {
        check();
        if (!camera.supports(Operation.FOCUS_CONTROL) || !camera.supports(Operation.CAPTURE)) {
            throw new UnsupportedOperationException("Focus and shutter control are required");
        }
        var grid = spec.grid();
        var offsets = spec.indices().stream().map(grid::ev).toList();
        var provider = camera instanceof DeferredCaptureProvider supported ? supported : null;
        try (var exposure = new ExposureSequence(camera, offsets)) {
            if (!spec.testing() && (spec.deferred() != (provider != null)
                    || !ExposureCompensationState.matches(spec.baseEv(), exposure.absoluteEv(0) - offsets.getFirst()))) {
                throw new Stopped("PORTRAIT_SETTINGS_CHANGED");
            }
            preview = PortraitPreview.inspect(camera);
            if (!spec.testing() && !PortraitPreview.compatible(spec.preview(), preview)) {
                throw new Stopped("PORTRAIT_SCENE_CHANGED");
            }
            check();
            if (provider != null && !spec.testing()) {
                try (var batch = provider.prepareDeferredCapture(offsets.size(), true)) {
                    try {
                        for (int i = 0; i < offsets.size(); i++) capture(camera, exposure, i, batch);
                    } catch (CancellationException | Stopped stop) {
                        if (!timings.isEmpty()) batch.transfer(result -> publish(exposure, result));
                        throw stop;
                    }
                    batch.transfer(result -> publish(exposure, result));
                }
            } else {
                for (int i = 0; i < offsets.size(); i++) {
                    check();
                    // Test transfers deliberately finish before advancing the lens.
                    try (var single = provider == null ? null : provider.prepareDeferredCapture(1, true)) {
                        capture(camera, exposure, i, single);
                        if (single != null) single.transfer(result -> publish(exposure, result));
                        if (received != i + 1) throw new Stopped("PORTRAIT_INCOMPLETE");
                    }
                }
            }
            if (received != offsets.size()) throw new Stopped("PORTRAIT_INCOMPLETE");
        }
    }

    private void capture(CameraBackend camera, ExposureSequence exposure, int i,
                         DeferredCaptureProvider.DeferredSequence batch) {
        var grid = spec.grid();
        int index = spec.indices().get(i);
        int previous = position;
        long focus = System.nanoTime();
        // Reproduce every tested lens movement, even when an intermediate shutter was eliminated.
        while (position < grid.position(index)) {
            check();
            camera.setFocus(new FocusCommand(grid.focusStep() < 0 ? FocusCommand.Direction.NEAR
                    : FocusCommand.Direction.FAR, Math.abs(grid.focusStep())));
            position++;
            if (position < grid.position(index)) waitForLens(grid.settleMillis());
        }
        long ev = System.nanoTime();
        check();
        exposure.apply(i);
        long applied = System.nanoTime();
        waitForLens(grid.settleMillis());
        check();
        long trigger = System.nanoTime();
        if (i == 0) started = trigger;
        CaptureResult result = null;
        if (batch == null) result = ProcessingCaptureProvider.capture(camera);
        else batch.trigger();
        timings.add(new Timing(index, position, position - previous, previous == position ? 0 : millis(ev - focus), millis(applied - ev), millis(System.nanoTime() - trigger),
                TimeUnit.NANOSECONDS.toMillis(trigger - started), batch != null, i == 0 ? preview : null));
        if (batch == null) publish(exposure, result);
    }

    private void publish(ExposureSequence exposure, CaptureResult result) {
        if (received >= timings.size()) throw new Stopped("PORTRAIT_INCOMPLETE");
        Timing timing = timings.get(received);
        sink.accept(new RecipeCaptureService.Frame(received, 0, received, spec.grid().ev(timing.gridIndex()),
                exposure.absoluteEv(received), result), timing);
        received++;
    }

    private void waitForLens(long remaining) {
        while (remaining > 0) {
            check();
            long slice = Math.min(50, remaining);
            try { Thread.sleep(slice); }
            catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                throw new CancellationException();
            }
            remaining -= slice;
        }
    }

    private void check() {
        if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new CancellationException();
        if (!spec.testing() && !timings.isEmpty()
                && System.nanoTime() - started >= TimeUnit.MILLISECONDS.toNanos(spec.maxMillis())) {
            throw new Stopped("PORTRAIT_WINDOW_EXCEEDED");
        }
    }

    private static long millis(long nanos) { return Math.max(1, Math.ceilDiv(nanos, 1_000_000L)); }
}
