package com.photographer.focusstack.cr3.cli;

import com.google.gson.Gson;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Single-use incremental equivalent of calibrate-sensor and calibrate-live. */
public final class CalibrationSeries {
    private final SensorCalibration.Sweep sweep = new SensorCalibration.Sweep();
    private final List<LiveCalibration.Measurement> measurements = new ArrayList<>();

    public record Profiles(String sensor, String live) {}

    public void add(byte[] preview, byte[] a, byte[] b, int iso, double aperture, double seconds) throws Exception {
        if (sweep.empty() != (preview == null)) throw new IllegalArgumentException("Expected one dark pair first");
        Path file = Files.createTempFile("photographer-pair-", ".tmp");
        try {
            var first = SensorSample.read(Files.write(file, a));
            if (first.iso() != iso || Math.abs(first.aperture() - aperture) > aperture * .035
                    || Math.abs(first.seconds() - seconds) > seconds * .08) {
                throw new IllegalArgumentException("CR3 exposure does not match the requested setting");
            }
            sweep.add(first, SensorSample.read(Files.write(file, b)));
            if (preview != null) {
                measurements.add(LiveCalibration.measure(LiveCalibration.load(Files.write(file, preview)), first));
            }
        } finally {
            Files.deleteIfExists(file);
        }
    }

    public Profiles finish(String cameraId) {
        var sensor = sweep.finish();
        var live = LiveCalibration.fit(measurements.stream().map(m -> m.normalize(sensor)).toList(), sensor, cameraId);
        var gson = new Gson();
        return new Profiles(gson.toJson(sensor), gson.toJson(live));
    }
}
