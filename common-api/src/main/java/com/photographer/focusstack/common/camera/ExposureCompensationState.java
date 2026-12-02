package com.photographer.focusstack.common.camera;

import java.util.List;

/** Current EV and the finite camera-advertised choices in its current mode. */
public record ExposureCompensationState(double currentEv, List<Double> supportedEv) {
    public ExposureCompensationState {
        if (!Double.isFinite(currentEv) || supportedEv == null || supportedEv.isEmpty()
                || supportedEv.size() > 256
                || supportedEv.stream().anyMatch(value -> value == null || !Double.isFinite(value))) {
            throw new IllegalArgumentException("Invalid exposure capability");
        }
        supportedEv = List.copyOf(supportedEv);
    }

    public double requireSupported(double requestedEv) {
        return supportedEv.stream().filter(value -> matches(value, requestedEv)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Requested EV is not supported by the camera"));
    }

    public static boolean matches(double left, double right) {
        return Double.isFinite(left) && Double.isFinite(right) && Math.abs(left - right) < 0.000001;
    }
}
