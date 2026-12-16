package com.photographer.focusstack.analysis.service;

import com.photographer.focusstack.ai.local.YuNet;
import com.photographer.focusstack.camera.service.FrameDataStore.OriginalFrame;
import com.photographer.focusstack.face.analysis.PortraitExposure;
import com.photographer.focusstack.face.analysis.PortraitFace;
import com.photographer.focusstack.face.analysis.PortraitFocusStack;
import com.photographer.focusstack.face.analysis.PortraitFocusStack.Area;
import com.photographer.focusstack.face.analysis.PortraitFocusStack.Assessment;
import com.photographer.focusstack.face.analysis.PortraitFocusStack.State;
import com.photographer.focusstack.face.analysis.PortraitFusion;
import com.photographer.focusstack.face.analysis.PortraitFusion.InvalidPortrait;
import com.photographer.focusstack.face.analysis.PortraitFusion.Settings;
import com.photographer.focusstack.face.analysis.PortraitFusion.Use;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Score once, then stream one donor at a time under the same reservation as the output encoder. */
@Service
public final class PortraitProcessor {
    private final StackFileProcessor files;
    private final RawDecodeBudget budget;

    public PortraitProcessor(StackFileProcessor files, RawDecodeBudget budget) {
        this.files = files;
        this.budget = budget;
    }

    public record Frame(int position, Use use, double eyeDetail) {}
    public record Report(int reference, List<Frame> frames, Settings settings, String source,
                         int width, int height, long blendedPixels, long rejectedEdges, long rejectedChanges,
                         long clippedPixels, List<PortraitFocusStack.Assessment> focusAreas) {}
    @FunctionalInterface
    public interface Output {
        void write(BufferedImage reference, BufferedImage portrait, Report report) throws IOException;
    }

    public static void validate(int count, int reference, Settings settings) {
        if (count < 1 || count > 12 || reference < 0 || reference > count) {
            throw new InvalidPortrait("Use 1–12 frames and choose a reference from this series");
        }
        if (settings.focusStack() && count < 2) throw new InvalidPortrait("A focus stack needs at least two frames");
        if (!settings.targets().isEmpty() && reference == 0) throw new InvalidPortrait("Pin a reference for custom markers");
        if (settings.doubleSize() && count < 3) {
            throw new InvalidPortrait("Use at least three distinct frames for experimental 2×");
        }
    }

    public void process(List<OriginalFrame> originals, int reference, Settings settings, Output output)
            throws IOException {
        validate(originals.size(), reference, settings);
        var series = inspect(originals, settings.doubleSize());
        var inputs = series.inputs();
        var size = inputs.getFirst().size();
        long pixels = series.pixels();
        long largest = series.largest();
        long outputPixels = pixels * (settings.doubleSize() ? 4 : 1);
        // The final RGB output replaces the donor. Reserve anchor, packed analysis copies,
        // extra RGB16 decoder storage and the larger of accumulation or rendering scratch.
        long bytes = (80L << 20) + largest + 18 * pixels + 16 * outputPixels;
        if (bytes > budget.capacityBytes()) throw new InvalidPortrait("Use smaller frames or native size for the decode budget");
        try (var lease = budget.acquire(bytes, budget.capacityWorkers()); var detector = new YuNet()) {
            int best = -1;
            double[] scores = new double[inputs.size()];
            PortraitFace[] faces = new PortraitFace[inputs.size()];
            BufferedImage anchor = null;
            for (int i = 0; i < inputs.size(); i++) {
                var image = read(inputs.get(i), lease.workers(), i);
                var detected = detector.detect(image);
                if (detected.size() > 1) throw new InvalidPortrait("Multiple faces detected in frame " + (i + 1));
                if (detected.isEmpty()) continue;
                var face = convert(detected.getFirst());
                if (!face.usable(size.width, size.height)) continue;
                faces[i] = face;
                scores[i] = face.score(image);
                if (reference == i + 1 || reference == 0 && (best < 0 || scores[i] > scores[best])) {
                    best = i;
                    anchor = image;
                }
            }
            if (best < 0) throw new InvalidPortrait("No usable single face. Choose a clear, upright, frontal reference.");
            var stack = settings.focusStack() ? new PortraitFocusStack(anchor, faces[best], settings, best + 1) : null;
            var fusion = stack == null ? new PortraitFusion(anchor, faces[best], settings) : null;
            var results = new ArrayList<Frame>();
            for (int i = 0; i < inputs.size(); i++) {
                Use use;
                if (i == best) use = Use.REFERENCE;
                else if (faces[i] == null) use = Use.NO_FACE;
                else if (settings.blend() == 0) use = Use.DISABLED;
                else {
                    var image = read(inputs.get(i), lease.workers(), i);
                    use = stack != null ? stack.add(image, faces[i], i + 1) : fusion.add(image, faces[i]);
                }
                results.add(new Frame(i + 1, use, scores[i]));
            }
            var stacked = stack == null ? null : stack.finish();
            if (stacked != null) {
                results.replaceAll(f -> f.use() == Use.CONTRIBUTED && !stacked.contributors().contains(f.position())
                        ? new Frame(f.position(), Use.NOT_SHARPER, f.eyeDetail()) : f);
            }
            var result = stacked == null ? fusion.finish() : stacked.result();
            BufferedImage portrait = result.image();
            var report = new Report(best + 1, List.copyOf(results), settings, inputs.getFirst().source().name(),
                    portrait.getWidth(), portrait.getHeight(), result.blendedPixels(), result.rejectedEdges(),
                    result.rejectedChanges(), result.clippedPixels(), stacked == null ? List.of() : stacked.areas());
            output.write(anchor, portrait, report);
        }
    }

    private record Series(List<StackFileProcessor.Input> inputs, long largest, long pixels) {}

    private Series inspect(List<OriginalFrame> originals, boolean doubleSize) {
        var inputs = new ArrayList<StackFileProcessor.Input>();
        long largest = 0;
        for (var file : originals) {
            StackFileProcessor.Input input;
            try {
                input = files.inspect(file, true);
            } catch (IOException | IllegalArgumentException unreadable) {
                throw new InvalidPortrait("Cannot read portrait " + (inputs.size() + 1) + ". Use JPEG, PNG, BMP or supported CR3.");
            }
            if (!inputs.isEmpty() && (!inputs.getFirst().size().equals(input.size())
                    || inputs.getFirst().source() != input.source())) {
                throw new InvalidPortrait("Use matching dimensions and do not mix RAW and developed images");
            }
            inputs.add(input);
            largest = Math.max(largest, input.estimatedBytes());
        }
        var size = inputs.getFirst().size();
        long pixels = (long) size.width * size.height;
        long outputPixels = pixels * (doubleSize ? 4 : 1);
        if (pixels > 32_000_000 || outputPixels > 32_000_000 || Math.min(size.width, size.height) < 64) {
            throw new InvalidPortrait("Use dimensions of at least 64 px and at most 32 MP on output");
        }
        return new Series(inputs, largest, pixels);
    }

    /** Focus is a cumulative position in the calibrated drive sequence. EV is relative to the starting setting. */
    public record Shot(OriginalFrame original, int focus, double ev) {}
    public record Format(int width, int height, String source) {}
    public record Sample(double detail, boolean shadows, boolean highlights) {}
    public record Probe(Map<String, Sample> areas, double eyeSpan, double centerX, double centerY, double level) {}
    private record Detection(PortraitFace face, Probe probe, double eyes) {}
    private record BurstFrame(int position, Use use, double eyeDetail, int focus, double ev) {}
    private record BurstReport(int reference, List<BurstFrame> frames, Settings settings, String source,
                               int width, int height, long blendedPixels, long rejectedEdges, long rejectedChanges,
                               long clippedPixels, List<PortraitFocusStack.Assessment> focusAreas,
                               List<String> unresolvedAreas, long shadowPixels, long liftedPixels,
                               Map<String, Double> expectedPeaks) {}

    private Series inspectShots(List<Shot> shots, int minimum) {
        if (shots.size() < minimum || shots.size() > 24) {
            throw new InvalidPortrait("Use " + minimum + "–24 portrait frames");
        }
        for (Shot shot : shots) {
            if (shot == null || shot.original() == null || !Double.isFinite(shot.ev()) || Math.abs(shot.ev()) > 20) {
                throw new InvalidPortrait("Missing original or invalid exposure");
            }
        }
        return inspect(shots.stream().map(Shot::original).toList(), false);
    }

    /** Inspect dimensions and development type without decoding the full raster. */
    public Format format(Shot shot) {
        var input = inspectShots(List.of(shot), 1).inputs().getFirst();
        return new Format(input.size().width, input.size().height, input.source().name());
    }

    /** Measurements retain no pixels, paths or filenames from the calibration photographs. */
    public List<Probe> measure(List<Shot> shots) throws IOException {
        var series = inspectShots(shots, 1);
        try (var lease = reserve(series); var detector = new YuNet()) {
            return detect(shots, series, lease.workers(), detector).stream().map(Detection::probe).toList();
        }
    }

    private RawDecodeBudget.Lease reserve(Series series) throws IOException {
        // Also check the later rendering budget before accepting a calibration.
        // Three RGB16 working rasters, original anchor, packed registration proxies,
        // floating weights and spare space for deep decoding, in addition to the file estimate.
        long bytes = (80L << 20) + series.largest() + 38 * series.pixels();
        if (bytes > budget.capacityBytes()) throw new InvalidPortrait("Portrait frames exceed the decode budget");
        return budget.acquire(bytes, budget.capacityWorkers());
    }

    private static List<Detection> detect(List<Shot> shots, Series series, int workers, YuNet detector) throws IOException {
        var detections = new ArrayList<Detection>();
        for (int i = 0; i < shots.size(); i++) {
            var image = read(series.inputs().get(i), workers, i);
            var exposure = new PortraitExposure(image, shots.get(i).ev());
            var people = detector.detect(exposure.normalized());
            if (people.isEmpty()) people = detector.detect(image);
            var face = people.size() == 1 ? convert(people.getFirst()) : null;
            if (face == null || !face.usable(image.getWidth(), image.getHeight())) {
                throw new InvalidPortrait("Expected one clear, nearly frontal face in frame " + (i + 1));
            }
            var measurement = exposure.measure(face);
            var areas = new LinkedHashMap<String, Sample>();
            measurement.areas().forEach((a, r) -> areas.put(a.name(), new Sample(r.detail(), r.shadows(), r.highlights())));
            var probe = new Probe(Map.copyOf(areas), face.span(), (face.left().x() + face.right().x()) / 2,
                    (face.left().y() + face.right().y()) / 2, measurement.level());
            double eyes = Math.min(eyeDetail(measurement, Area.LEFT_EYE), eyeDetail(measurement, Area.RIGHT_EYE));
            detections.add(new Detection(face, probe, eyes));
        }
        return detections;
    }

    private static double eyeDetail(PortraitExposure.Measurement measurement, Area area) {
        var reading = measurement.areas().get(area);
        return reading == null ? 0 : reading.detail() * (reading.highlights() ? 1 : .5);
    }

    /** Only final originals enter this operation. Registration and all quality checks run again. */
    public void renderBurst(List<Shot> shots, Path bundle, ObjectMapper json) throws IOException {
        renderBurst(shots, bundle, json, Map.of());
    }

    public void renderBurst(List<Shot> shots, Path bundle, ObjectMapper json, Map<String, Double> expectedPeaks)
            throws IOException {
        combine(shots, expectedPeaks, (anchor, portrait, report) -> {
            try (var zip = new ZipOutputStream(Files.newOutputStream(bundle))) {
                zip.setLevel(0);
                write(zip, "reference.png", anchor);
                write(zip, "portrait.png", portrait);
                write(zip, "portrait.tiff", portrait);
                zip.putNextEntry(new ZipEntry("report.json"));
                zip.write(json.writeValueAsBytes(report));
                zip.closeEntry();
            }
        });
    }

    /** Exercise the real alignment and blending on calibration frames, discarding the trial images. */
    public List<String> checkBurst(List<Shot> shots, Map<String, Double> expectedPeaks) throws IOException {
        return combine(shots, expectedPeaks, (anchor, portrait, report) -> {});
    }

    @FunctionalInterface
    private interface BurstOutput {
        void write(BufferedImage anchor, BufferedImage portrait, BurstReport report) throws IOException;
    }

    private List<String> combine(List<Shot> shots, Map<String, Double> expectedPeaks, BurstOutput outputConsumer)
            throws IOException {
        var series = inspectShots(shots, 2);
        try (var lease = reserve(series); var detector = new YuNet()) {
            var detected = detect(shots, series, lease.workers(), detector);
            int best = 0;
            for (int i = 1; i < shots.size(); i++) {
                if (detected.get(i).eyes() > detected.get(best).eyes()) best = i;
            }
            if (detected.get(best).eyes() < 3) throw new InvalidPortrait("No reliable eye detail in the final series");
            var anchor = read(series.inputs().get(best), lease.workers(), best);
            var stack = PortraitFocusStack.burst(anchor, detected.get(best).face(), best + 1, shots.get(best).ev());
            var frames = new ArrayList<BurstFrame>();
            for (int i = 0; i < shots.size(); i++) {
                var shot = shots.get(i);
                Use use = i == best ? Use.REFERENCE : stack.addExposure(
                        read(series.inputs().get(i), lease.workers(), i), detected.get(i).face(), i + 1, shot.ev());
                frames.add(new BurstFrame(i + 1, use, detected.get(i).eyes(), shot.focus(), shot.ev()));
            }
            var output = stack.finish();
            var result = output.result();
            var areas = output.areas().stream().map(a -> compare(a, stack, expectedPeaks)).toList();
            var unresolved = areas.stream()
                    .filter(a -> (a.state() != State.RETAINED && a.state() != State.IMPROVED)
                            || !stack.coversExposure(a.area(), expectedPeaks.getOrDefault(a.area().name(), 0.)))
                    .map(a -> a.area().name()).toList();
            var report = new BurstReport(best + 1, frames, new Settings(0, 0, 100, false, true, Map.of()),
                    series.inputs().getFirst().source().name(), anchor.getWidth(), anchor.getHeight(),
                    result.blendedPixels(), result.rejectedEdges(), result.rejectedChanges(), result.clippedPixels(),
                    areas, unresolved, stack.shadowPixels(), stack.liftedPixels(), expectedPeaks);
            outputConsumer.write(anchor, result.image(), report);
            return unresolved;
        }
    }

    // A reduced sequence can omit the blurry samples which established the peak
    // during calibration. Never use that exception to excuse a failed motion check.
    private static Assessment compare(Assessment a, PortraitFocusStack stack, Map<String, Double> peaks) {
        Double expected = peaks.get(a.area().name());
        if (expected == null || a.comparableFrames() < 2 || a.state() == State.MOTION
                || a.state() == State.OUTSIDE || a.state() == State.LOW_DETAIL) return a;
        State state = a.state();
        if (a.fusedDetail() < Math.max(3, .85 * Math.max(a.peakDetail(), expected))) state = State.SOFT;
        else if (state == State.NO_PEAK && expected >= 3 && stack.coversExposure(a.area(), expected)) {
            state = a.fusedDetail() > 1.05 * a.referenceDetail() ? State.IMPROVED : State.RETAINED;
        }
        return new Assessment(a.area(), a.x(), a.y(), a.radius(), state, a.peakFrame(), a.comparableFrames(),
                a.referenceDetail(), a.peakDetail(), a.fusedDetail());
    }

    private static void write(ZipOutputStream zip, String name, BufferedImage image) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        if (!ImageIO.write(image, name.endsWith(".tiff") ? "TIFF" : "png", zip)) {
            throw new IOException("Missing image writer");
        }
        zip.closeEntry();
    }

    private static BufferedImage read(StackFileProcessor.Input input, int workers, int index) {
        try {
            var image = StackFileProcessor.read(input, workers, null, true);
            // ImageIO writes a grayscale PNG using its sample values while getRGB()
            // applies a nonlinear conversion. Use the same displayed levels for both PNGs.
            if (image.getType() == BufferedImage.TYPE_BYTE_GRAY || image.getType() == BufferedImage.TYPE_USHORT_GRAY) {
                var rgb = new BufferedImage(image.getWidth(), image.getHeight(), BufferedImage.TYPE_INT_RGB);
                int divisor = image.getType() == BufferedImage.TYPE_BYTE_GRAY ? 1 : 257;
                for (int y = 0; y < image.getHeight(); y++) {
                    for (int x = 0; x < image.getWidth(); x++) {
                        int level = (image.getRaster().getSample(x, y, 0) + divisor / 2) / divisor;
                        rgb.setRGB(x, y, level * 0x10101);
                    }
                }
                return rgb;
            }
            return image;
        } catch (IOException | IllegalArgumentException unreadable) {
            throw new InvalidPortrait("Cannot develop portrait " + (index + 1) + ". Check the original or export a PNG.");
        }
    }

    private static PortraitFace convert(YuNet.Face face) {
        return new PortraitFace(point(face.left()), point(face.right()), point(face.nose()),
                point(face.mouthLeft()), point(face.mouthRight()));
    }

    private static PortraitFace.Point point(YuNet.Point p) {
        return new PortraitFace.Point(p.x(), p.y());
    }
}
