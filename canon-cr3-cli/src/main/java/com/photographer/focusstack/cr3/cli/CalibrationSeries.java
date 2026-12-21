package com.photographer.focusstack.cr3.cli;

import com.google.gson.Gson;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Single-use fit followed by fresh, independent observations at three signal levels. */
public final class CalibrationSeries {
    private final SensorCalibration.Sweep sweep = new SensorCalibration.Sweep();
    private final List<LiveCalibration.Measurement> measurements = new ArrayList<>();
    private final List<Double> times = new ArrayList<>();
    private final List<Point> points = new ArrayList<>();
    private SensorCalibration sensor;
    private LiveCalibration live;
    private int checks;
    private double focalMm;
    private double sumSquares, worst;

    public record Point(double seconds, double[] signal) {}
    public record Quality(int checks, double rmse, double maximum, double focalMm, List<Point> points) {}
    public record Profiles(String sensor, String live, Quality quality) {
        public Profiles(String sensor, String live) { this(sensor, live, null); }
    }

    public record Metrics(String model, int bits, double[] range, double[] inputNoise, double fitError) {}

    public static Metrics metrics(Profiles profiles) {
        var json = new Gson();
        var sensor = json.fromJson(profiles.sensor(), SensorCalibration.class);
        var live = json.fromJson(profiles.live(), LiveCalibration.class);
        double[] range = new double[4];
        double[] noise = new double[4];
        boolean usable = true;
        for (int i = 0; i < 4; i++) {
            var channel = sensor.channels()[i];
            range[i] = channel.dynamicRangeEv();
            // The fitted shot variance slope estimates conversion gain in DN per electron.
            if (channel.shotSlope() > 0 && channel.validationRmse() < channel.baselineRmse()) {
                noise[i] = Math.sqrt(channel.readVariance()) / channel.shotSlope();
                usable &= Double.isFinite(noise[i]) && noise[i] > 0;
            } else {
                usable = false;
            }
        }
        return new Metrics(sensor.model(), sensor.bits(), range, usable ? noise : null,
                java.util.Arrays.stream(live.errors()).max().orElseThrow());
    }

    public void add(byte[] preview, byte[] a, byte[] b, int iso, double aperture, double seconds) throws Exception {
        if (sweep.empty() != (preview == null)) throw new IllegalArgumentException("Expected one dark pair first");
        Path file = Files.createTempFile("photographer-pair-", ".tmp");
        try {
            var first = SensorSample.read(Files.write(file, a));
            if (first.iso() != iso || Math.abs(first.aperture() - aperture) > aperture * .035
                    || Math.abs(first.seconds() - seconds) > seconds * .08) {
                throw new IllegalArgumentException("CR3 exposure does not match the requested setting");
            }
            var second = SensorSample.read(Files.write(file, b));
            measure(first, second, seconds, preview == null ? null : LiveCalibration.load(Files.write(file, preview)));
        } finally {
            Files.deleteIfExists(file);
        }
    }

    void measure(SensorSample first, SensorSample second, double seconds, java.awt.image.BufferedImage image) {
        if (image == null) focalMm = first.focalMm();
        if (Math.abs(first.focalMm() - focalMm) > .05 || Math.abs(second.focalMm() - focalMm) > .05) {
            throw new IllegalArgumentException("EXIF focal length changed");
        }
        if (live == null) {
            sweep.add(first, second);
            if (image != null) {
                measurements.add(LiveCalibration.measure(image, first));
                times.add(seconds);
            }
        } else {
            sensor.check(first);
            sensor.check(second);
            first.pair(second);
            verify(LiveCalibration.observe(image, first, sensor));
            verify(LiveCalibration.observe(image, second, sensor));
        }
    }

    public void fit(String cameraId) {
        sensor = sweep.finish();
        var observations = measurements.stream().map(m -> m.normalize(sensor)).toList();
        live = LiveCalibration.fit(observations, sensor, cameraId);
        for (int i = 0; i < times.size(); i++) points.add(new Point(times.get(i), observations.get(i).raw()));
    }

    public int controlIndex(int control) {
        double target = new double[]{.10, .50, .90}[control];
        return java.util.stream.IntStream.range(0, points.size()).boxed()
                .filter(i -> {
                    double v = points.get(i).signal()[1];
                    return control == 0 ? v <= .15 : control == 1 ? v >= .3 && v <= .7 : v >= .75;
                })
                .min(java.util.Comparator.comparingDouble(i -> Math.abs(points.get(i).signal()[1] - target)))
                .orElseThrow();
    }

    static double residual(double[] curve, double rgb, double raw) {
        int lo = (int)rgb;
        return Math.abs(curve[lo] + (rgb - lo) * (curve[Math.min(255,lo+1)] - curve[lo]) - raw);
    }

    private void verify(LiveCalibration.Observation observation) {
        for (int c = 0; c < 3; c++) {
            double error = residual(live.curves()[c], observation.rgb()[c], observation.raw()[c]);
            if (!Double.isFinite(error) || error > .12) throw new IllegalArgumentException("Control error exceeds 12% of saturation");
            sumSquares += error * error;
            worst = Math.max(worst, error);
        }
        checks++;
    }

    public Profiles finish(String cameraId) {
        double rmse = Math.sqrt(sumSquares / (3 * checks));
        if (checks != 6 || !live.cameraId().equals(cameraId) || !(rmse <= .08)) {
            throw new IllegalArgumentException("Need three fresh control pairs with RMSE at most 8%");
        }
        var gson = new Gson();
        return new Profiles(gson.toJson(sensor), gson.toJson(live), new Quality(checks, rmse, worst, focalMm, List.copyOf(points)));
    }
}
