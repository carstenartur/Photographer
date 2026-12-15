package com.photographer.focusstack.analysis.service;

import com.photographer.focusstack.ai.local.YuNet;
import com.photographer.focusstack.camera.service.FrameDataStore.OriginalFrame;
import com.photographer.focusstack.face.analysis.PortraitFace;
import com.photographer.focusstack.face.analysis.PortraitFocusStack;
import com.photographer.focusstack.face.analysis.PortraitFusion;
import com.photographer.focusstack.face.analysis.PortraitFusion.InvalidPortrait;
import com.photographer.focusstack.face.analysis.PortraitFusion.Settings;
import com.photographer.focusstack.face.analysis.PortraitFusion.Use;
import org.springframework.stereotype.Service;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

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
        long outputPixels = pixels * (settings.doubleSize() ? 4 : 1);
        if (pixels > 32_000_000 || outputPixels > 32_000_000 || Math.min(size.width, size.height) < 64) {
            throw new InvalidPortrait("Use dimensions of at least 64 px and at most 32 MP on output");
        }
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
