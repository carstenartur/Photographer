package com.photographer.focusstack.cr3.cli;

import com.photographer.focusstack.cr3.decode.Cr3Decoder;
import com.photographer.focusstack.cr3.processing.BlackLevel;
import com.photographer.focusstack.cr3.raw.Cr3RawImage;

import java.nio.file.Path;
import java.util.Locale;

/** Linear mosaic statistics relative to the digital code ceiling, before white balance. */
final class RawExposure {
    private RawExposure() {}

    static void print(Path path) throws Exception {
        try (var decoder = new Cr3Decoder()) {
            decoder.setInput(path);
            var raw = decoder.prepareRawDevelopment(0);
            var channels = measure(raw.image(), raw.blackLevel(), raw.sensorX(), raw.sensorY());
            System.out.println("Bayer: digital full scale only; physical saturation may occur earlier.");
            System.out.println("Site   Samples   At-black   At-ceiling   P99.9   Reserve(EV)");
            double least = Double.POSITIVE_INFINITY;
            for (var channel : channels) {
                double high = channel.quantile(0.999);
                double reserve = high > 0 ? -Math.log(high) / Math.log(2) : Double.POSITIVE_INFINITY;
                least = Math.min(least, reserve);
                System.out.printf(Locale.ROOT, "%-3s %10d %10d %12d %8.3f%% %s%n", channel.name,
                        channel.count, channel.dark, channel.clipped, high * 100,
                        Double.isFinite(reserve) ? String.format(Locale.ROOT, "%.2f", Math.abs(reserve)) : "n/a");
            }
            System.out.println(nextTrial(channels));
            if (Double.isFinite(least)) {
                System.out.printf(Locale.ROOT, "Limiting P99.9 reserve: %.2f EV%n", Math.abs(least));
            }
        }
    }

    // A clipped image cannot tell us how far the lost highlights extended.
    static String nextTrial(Channel[] channels) {
        double peak = 0;
        for (Channel channel : channels) {
            if (channel.count == 0) return "Insufficient samples.";
            if (channel.clipped * 1000L >= channel.count) {
                return "Highlight trial: -1 EV and measure again. Preserve the original for shadows.";
            }
            peak = Math.max(peak, channel.quantile(.999));
        }
        if (peak < .01) return "Very low signal. Check the scene or dark-frame setup before metering.";
        // Target 75% of code range, rounded down to thirds of a stop, at most one stop per trial.
        int thirds = Math.clamp((int) Math.floor(3 * Math.log(.75 / peak) / Math.log(2)), -3, 3);
        return thirds == 0 ? "Keep exposure for the next trial."
                : String.format(Locale.ROOT, "Highlight trial: %+.2f EV and measure again (75%% P99.9 target).",
                        thirds / 3.0);
    }

    static Channel[] measure(Cr3RawImage image, BlackLevel black, int left, int top) {
        Channel[] channels = {new Channel("R"), new Channel("Gr"), new Channel("Gb"), new Channel("B")};
        int red = image.bayerPattern().name().indexOf('R');
        int max = image.maxValue();
        int[] pixels = image.data();
        for (int y = 0; y < image.height(); y++) {
            for (int phase = 0; phase < 2; phase++) {
                int site = (((top + y) & 1) * 2 + ((left + phase) & 1)) ^ red;
                Channel channel = channels[site];
                int floor = black == null ? 0 : black.levelAt(left + phase, top + y, image.bayerPattern());
                if (floor < 0 || floor >= max) throw new IllegalArgumentException("Invalid black level");
                for (int x = phase; x < image.width(); x += 2) {
                    int value = pixels[y * image.width() + x];
                    if (value <= floor) channel.dark++;
                    if (value >= max) channel.clipped++;
                    int signal = Math.clamp(value, floor, max) - floor;
                    channel.bins[(int) (signal * 65535L / (max - floor))]++;
                    channel.count++;
                }
            }
        }
        return channels;
    }

    static final class Channel {
        final String name;
        final int[] bins = new int[65536];
        int count;
        int dark;
        int clipped;

        Channel(String name) { this.name = name; }

        double quantile(double fraction) {
            if (count == 0) return 0;
            int remaining = (int) Math.ceil(count * fraction);
            for (int i = 0; i < bins.length; i++) {
                remaining -= bins[i];
                if (remaining <= 0) return i / 65535.0;
            }
            throw new IllegalStateException("Incomplete histogram");
        }
    }
}
