package com.photographer.focusstack.capture;

import com.photographer.focusstack.common.camera.CameraBackend;
import com.photographer.focusstack.common.camera.ExposureCompensationProvider;
import com.photographer.focusstack.common.camera.ExposureCompensationState;

import java.util.List;

/** Validates the whole sequence before mutation and restores exposure on close. */
public final class ExposureSequence implements AutoCloseable {
    private final ExposureCompensationProvider provider;
    private final double original;
    private final List<Double> targets;
    private boolean changed;

    public ExposureSequence(CameraBackend backend, List<Double> offsets) {
        if (offsets == null || offsets.isEmpty() || offsets.size() > 1000
                || offsets.stream().anyMatch(value -> value == null || !Double.isFinite(value))) {
            throw new IllegalArgumentException("Invalid exposure sequence");
        }
        if (offsets.stream().allMatch(value -> ExposureCompensationState.matches(value, 0))) {
            provider = null;
            original = 0;
            targets = List.copyOf(offsets);
            return;
        }
        if (!(backend instanceof ExposureCompensationProvider supported)) {
            throw new UnsupportedOperationException("Acknowledged exposure compensation is unavailable");
        }
        provider = supported;
        var state = provider.getExposureCompensation();
        original = state.requireSupported(state.currentEv());
        targets = offsets.stream().map(value -> state.requireSupported(original + value)).toList();
    }

    public void apply(int index) {
        if (provider == null) return;
        // Even a failed write may have reached the camera; restoration is required.
        changed = true;
        setAndVerify(targets.get(index));
    }

    public Double absoluteEv(int index) {
        return provider == null ? null : targets.get(index);
    }

    private void setAndVerify(double target) {
        provider.setExposureCompensation(target);
        if (!ExposureCompensationState.matches(provider.getExposureCompensation().currentEv(), target)) {
            throw new IllegalStateException("Camera did not acknowledge the requested exposure");
        }
    }

    @Override
    public void close() {
        if (!changed) return;
        changed = false;
        // Cancellation must not prevent the one bounded restoration attempt.
        boolean interrupted = Thread.interrupted();
        try {
            setAndVerify(original);
        } catch (RuntimeException failure) {
            throw new ExposureRestoreException(failure);
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }
}
