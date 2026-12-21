package com.photographer.focusstack.cr3.cli;

import de.regelsuche.measurement.MinimumCover;

import javax.imageio.ImageIO;
import javax.imageio.stream.ImageInputStream;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;

/** Transfer curves from stationary neutral-target previews and corresponding sensor samples. */
record LiveCalibration(String schema, String cameraId, String model, int iso, double aperture,
                       int[] support, double[][] curves, double[] errors) {
    record Observation(double[] rgb, double[] raw) {}
    record Fit(double[] curve, double error) {}

    static LiveCalibration read(Path table, SensorCalibration profile, String cameraId) throws Exception {
        var pairs = new ArrayList<Observation>();
        var paths = new HashSet<Path>();
        for (String line : Files.readAllLines(table)) {
            if (line.isBlank() || line.startsWith("#")) continue;
            String[] fields = line.split("\t");
            if (fields.length != 2 || pairs.size() >= 48) throw new IllegalArgumentException("Expected 7–48 preview/RAW pairs");
            var preview = table.resolveSibling(fields[0]).toRealPath();
            var raw = table.resolveSibling(fields[1]).toRealPath();
            if (!paths.add(preview) || !paths.add(raw)) throw new IllegalArgumentException("Duplicate calibration input");
            var sample = SensorSample.read(raw);
            profile.check(sample);
            pairs.add(observe(load(preview), sample, profile));
        }
        return fit(pairs, profile, cameraId);
    }

    static BufferedImage load(Path file) throws Exception {
        try (ImageInputStream in = ImageIO.createImageInputStream(file.toFile())) {
            if (in == null) throw new IllegalArgumentException("Unreadable preview");
            var reader = ImageIO.getImageReaders(in).next();
            try {
                reader.setInput(in);
                if (!List.of("JPEG","PNG").contains(reader.getFormatName().toUpperCase(java.util.Locale.ROOT))
                        || (long) reader.getWidth(0)*reader.getHeight(0) > 16000000) {
                    throw new IllegalArgumentException("Use a JPEG or PNG up to 16 MP");
                }
                return reader.read(0);
            } finally {
                reader.dispose();
            }
        }
    }

    static Observation observe(BufferedImage preview, SensorSample sample, SensorCalibration profile) {
        return measure(preview, sample).normalize(profile);
    }

    record Measurement(double[] rgb, double[] sites) {
        Observation normalize(SensorCalibration profile) {
            double[] signal = sites.clone();
            for (int c = 0; c < 4; c++) {
                signal[c] = Math.clamp(signal[c] / profile.channels()[c].saturation(), 0., 1.);
            }
            return new Observation(rgb, new double[]{signal[0], Math.max(signal[1], signal[2]), signal[3]});
        }
    }

    static Measurement measure(BufferedImage preview, SensorSample sample) {
        double[] rgb = new double[3], sites = new double[4];
        int w = preview.getWidth(), h = preview.getHeight(), n = 0;
        for (int y = h*2/5; y < h*3/5; y++) {
            for (int x = w*2/5; x < w*3/5; x++) {
                int pixel = preview.getRGB(x,y);
                for (int c = 0; c < 3; c++) rgb[c] += (pixel >> (16-8*c)) & 255;
                n++;
            }
        }
        if (n < 16) throw new IllegalArgumentException("Preview too small");
        for (int c = 0; c < 3; c++) rgb[c] /= n;
        w = sample.raw().image().width();
        h = sample.raw().image().height();
        int[] counts = new int[4];
        for (int y = 2*h/5; y < 3*h/5; y++) {
            for (int x = 2*w/5; x < 3*w/5; x++) {
                int c = sample.site(x,y);
                sites[c] += sample.signal(x,y);
                counts[c]++;
            }
        }
        for (int c = 0; c < 4; c++) sites[c] /= counts[c];
        return new Measurement(rgb, sites);
    }

    static LiveCalibration fit(List<Observation> pairs, SensorCalibration profile, String cameraId) {
        if (pairs.size() < 7 || cameraId.isBlank()) throw new IllegalArgumentException("Need a profile ID and at least seven pairs");
        // Find an auditable minimum subset witnessing low, mid and high sensor response in all channels.
        var needs = new BitSet();
        needs.set(0,9);
        var coverage = new ArrayList<BitSet>();
        for (var pair : pairs) {
            var set = new BitSet();
            for (int c = 0; c < 3; c++) {
                double y = pair.raw[c];
                if (y <= .15) set.set(3*c);
                if (y >= .3 && y <= .7) set.set(3*c+1);
                if (y >= .95) set.set(3*c+2);
            }
            coverage.add(set);
        }
        var result = MinimumCover.solve(needs, coverage, 100000, false, ignored -> {});
        if (result.status() != MinimumCover.Status.MINIMUM) throw new IllegalArgumentException("Missing low, mid or high coverage");
        double[][] curves = new double[3][];
        double[] errors = new double[3];
        for (int c = 0; c < 3; c++) {
            var fit = fitChannel(pairs,c);
            curves[c] = fit.curve;
            errors[c] = fit.error;
        }
        return new LiveCalibration("photographer.live/1",cameraId,profile.model(),profile.iso(),profile.aperture(),
                result.selected().stream().mapToInt(i -> i+1).toArray(), curves, errors);
    }

    private static Fit fitChannel(List<Observation> pairs, int c) {
        var sorted = pairs.stream().sorted(Comparator.comparingDouble(p -> p.rgb[c])).toList();
        var nodes = new ArrayList<Observation>();
        for (var point : sorted) {
            if (!nodes.isEmpty()) {
                var prev = nodes.getLast();
                if (point.rgb[c] - prev.rgb[c] < 1) {
                    if (Math.abs(point.raw[c]-prev.raw[c]) > .04) throw new IllegalArgumentException("Ambiguous preview response");
                    continue;
                }
                if (point.raw[c] < prev.raw[c]) throw new IllegalArgumentException("Non-monotone preview response");
            }
            nodes.add(point);
        }
        if (nodes.size() < 7 || nodes.getLast().rgb[c]-nodes.getFirst().rgb[c] < 100) {
            throw new IllegalArgumentException("Insufficient preview range");
        }
        double squared = 0, baseline = 0;
        for (int i = 1; i < nodes.size()-1; i++) {
            var p = nodes.get(i);
            double diff = interpolate(nodes.get(i-1),nodes.get(i+1),c,p.rgb[c])-p.raw[c];
            squared += diff*diff;
            baseline += Math.pow(p.rgb[c]/255-p.raw[c],2);
        }
        double error = Math.sqrt(squared/(nodes.size()-2));
        if (error > .08 || squared >= baseline) throw new IllegalArgumentException("Transfer fails held-out comparison");
        double[] curve = new double[256];
        int next = 1;
        for (int x = 0; x < 256; x++) {
            while (next < nodes.size()-1 && nodes.get(next).rgb[c] < x) next++;
            curve[x] = Math.max(x == 0 ? 0 : curve[x-1],
                    interpolate(nodes.get(next-1), nodes.get(next), c, x));
        }
        return new Fit(curve,error);
    }

    private static double interpolate(Observation a, Observation b, int c, double x) {
        double t = Math.clamp((x-a.rgb[c])/(b.rgb[c]-a.rgb[c]),0.,1.);
        return a.raw[c]*(1-t)+b.raw[c]*t;
    }
}
