package com.photographer.focusstack.cr3.cli;

import com.photographer.focusstack.cr3.decode.Cr3Decoder;
import com.photographer.focusstack.cr3.decode.Cr3PreparedRaw;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;

/** Black-subtracted signal in native digital units, with sensor coordinates retained. */
record SensorSample(String model, int iso, double aperture, double seconds, Cr3PreparedRaw raw, double focalMm) {
    SensorSample(String model, int iso, double aperture, double seconds, Cr3PreparedRaw raw) {
        this(model, iso, aperture, seconds, raw, 0);
    }
    static final String[] SITES = {"R", "Gr", "Gb", "B"};

    static SensorSample read(Path path) throws Exception {
        try (var decoder = new Cr3Decoder()) {
            decoder.setInput(path);
            var meta = decoder.getMetadata();
            if (meta == null || meta.cameraModel() == null || meta.cameraModel().isBlank()
                    || meta.isoSpeed() <= 0 || !(meta.exposureTime() > 0) || !(meta.fNumber() > 0)) {
                throw new IOException("Missing model, ISO, aperture or shutter time in " + path.getFileName());
            }
            return new SensorSample(meta.cameraModel(), meta.isoSpeed(), meta.fNumber(),
                    meta.exposureTime(), decoder.prepareRawDevelopment(0), meta.focalLengthMm());
        }
    }

    int site(int x, int y) {
        return ((((y + raw.sensorY()) & 1) << 1) | ((x + raw.sensorX()) & 1))
                ^ raw.image().bayerPattern().name().indexOf('R');
    }

    int signal(int x, int y) {
        int floor = raw.blackLevel() == null ? 0 :
                raw.blackLevel().levelAt(raw.sensorX() + x, raw.sensorY() + y, raw.image().bayerPattern());
        return raw.image().data()[y * raw.image().width() + x] - floor;
    }

    record Pair(double[] signal, double[] variance, double[] drift, double[] spatialSigma) {}

    Pair pair(SensorSample other) {
        var image = raw.image();
        var second = other.raw.image();
        if (!model.equals(other.model) || iso != other.iso || aperture != other.aperture || seconds != other.seconds
                || image.width() != second.width() || image.height() != second.height()
                || image.bitDepth() != second.bitDepth() || image.bayerPattern() != second.bayerPattern()
                || raw.sensorX() != other.raw.sensorX() || raw.sensorY() != other.raw.sensorY()
                || Arrays.equals(image.data(), second.data())) {
            throw new IllegalArgumentException("Need two distinct frames at identical settings and geometry");
        }
        double[] mean = new double[4], m2 = new double[4], sum = new double[4];
        double[] squares = new double[4];
        int[] count = new int[4];
        // Use the central half of each dimension to reduce falloff and edge contamination.
        for (int y = image.height()/4; y < 3*image.height()/4; y++) {
            for (int x = image.width()/4; x < 3*image.width()/4; x++) {
                int c = site(x,y);
                double a = signal(x,y), b = other.signal(x,y);
                double delta = a - b - mean[c];
                mean[c] += delta / ++count[c];
                m2[c] += delta * (a - b - mean[c]);
                sum[c] += (a + b) / 2;
                squares[c] += (a+b)*(a+b)/4;
            }
        }
        for (int c = 0; c < 4; c++) {
            if (count[c] < 2) throw new IllegalArgumentException("Insufficient Bayer samples");
            sum[c] /= count[c];
            squares[c] = Math.sqrt(Math.max(0, squares[c]/count[c]-sum[c]*sum[c]));
            m2[c] /= 2.0 * (count[c] - 1);
        }
        return new Pair(sum, m2, mean, squares);
    }
}
