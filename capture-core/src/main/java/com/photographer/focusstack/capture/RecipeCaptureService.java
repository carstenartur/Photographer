package com.photographer.focusstack.capture;

import com.photographer.focusstack.common.camera.CameraBackend;
import com.photographer.focusstack.common.camera.CaptureResult;
import com.photographer.focusstack.common.camera.FocusCommand;
import com.photographer.focusstack.common.camera.Operation;
import com.photographer.focusstack.common.camera.ProcessingCaptureProvider;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/** Synchronous recipe execution; the composition layer owns camera and storage. */
public final class RecipeCaptureService {
    @FunctionalInterface
    interface Sleeper { void sleep(long milliseconds) throws InterruptedException; }
    private final LongSupplier nanoTime;
    private final Sleeper sleeper;

    public RecipeCaptureService() { this(System::nanoTime, Thread::sleep); }

    RecipeCaptureService(LongSupplier nanoTime, Sleeper sleeper) {
        this.nanoTime = nanoTime;
        this.sleeper = sleeper;
    }

    public record Frame(int index, int repeat, int step, double evOffset,
                        Double acknowledgedEv, CaptureResult capture) { }

    public void execute(CameraBackend backend, CaptureRecipe recipe, BooleanSupplier cancelled,
                        Consumer<Frame> sink) {
        Objects.requireNonNull(backend);
        Objects.requireNonNull(recipe);
        Objects.requireNonNull(cancelled);
        Objects.requireNonNull(sink);
        checkCancelled(cancelled);
        if (recipe.steps().stream().anyMatch(step -> step.focusStep() != 0)
                && !backend.supports(Operation.FOCUS_CONTROL)) {
            throw new UnsupportedOperationException("Relative focus movement is unavailable");
        }
        List<Double> offsets = new ArrayList<>(recipe.totalFrames());
        for (int repeat = 0; repeat < recipe.repeats(); repeat++) {
            for (var step : recipe.steps()) offsets.add(step.evOffset() + recipe.rampEvPerRepeat() * repeat);
        }
        try (var exposure = new ExposureSequence(backend, offsets)) {
            int index = 0;
            for (int repeat = 0; repeat < recipe.repeats(); repeat++) {
                long started = nanoTime.getAsLong();
                for (int stepIndex = 0; stepIndex < recipe.steps().size(); stepIndex++) {
                    checkCancelled(cancelled);
                    var step = recipe.steps().get(stepIndex);
                    if (step.focusStep() != 0) {
                        backend.setFocus(new FocusCommand(step.focusStep() < 0
                                ? FocusCommand.Direction.NEAR : FocusCommand.Direction.FAR, Math.abs(step.focusStep())));
                    }
                    checkCancelled(cancelled);
                    exposure.apply(index);
                    await(step.settleMillis(), cancelled);
                    checkCancelled(cancelled);
                    CaptureResult capture = recipe.preferRaw() ? ProcessingCaptureProvider.capture(backend) : backend.capture();
                    // Deliver before checking cancellation, so a completed shutter release is retained.
                    sink.accept(new Frame(index, repeat, stepIndex, offsets.get(index), exposure.absoluteEv(index), capture));
                    index++;
                }
                if (repeat + 1 < recipe.repeats()) {
                    long elapsedMillis = Math.max(0, (nanoTime.getAsLong() - started) / 1_000_000);
                    await(Math.max(0, recipe.intervalMillis() - elapsedMillis), cancelled);
                }
            }
        }
    }

    private void await(long milliseconds, BooleanSupplier cancelled) {
        long remaining = milliseconds;
        while (remaining > 0) {
            checkCancelled(cancelled);
            long wait = Math.min(remaining, 100);
            try {
                sleeper.sleep(wait);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new CancellationException("Capture recipe cancelled");
            }
            remaining -= wait;
        }
    }

    private static void checkCancelled(BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) {
            throw new CancellationException("Capture recipe cancelled");
        }
    }
}
