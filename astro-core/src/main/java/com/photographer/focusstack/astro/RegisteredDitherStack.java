package com.photographer.focusstack.astro;

import com.photographer.focusstack.astro.DitherCalibrationPlanner.Boundary;
import com.photographer.focusstack.astro.DitherCalibrationPlanner.Exposure;
import com.photographer.focusstack.astro.DitherCalibrationPlanner.Problem;
import com.photographer.focusstack.common.model.FrameTransform;
import com.photographer.focusstack.common.model.StarPoint;

import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/** Extracts a dither graph from the same star detector and translation estimator as astro capture. */
public final class RegisteredDitherStack {
    private final StarDetectionService detector = new StarDetectionService();
    private final FrameRegistrationService registration = new FrameRegistrationService();

    public record StarField(int width, int height, List<StarPoint> stars, double focus) {}
    public record Patch(int width, int height, int pixelsPerCell, double toleranceInCells,
            List<Integer> badSensorCells, Map<Integer, List<Integer>> exclusionsByFrame,
            List<Exposure> candidateExposures, Boolean testLossOfOne) {}
    public record Report(int referenceFrame, List<Integer> acceptedFrames, List<Integer> rejectedFrames,
            Problem problem, DitherCalibrationPlanner.Report design) {}

    public StarField extract(BufferedImage image) {
        int width = Math.min(2048, image.getWidth()), height = Math.min(2048, image.getHeight());
        int left = (image.getWidth() - width) / 2, top = (image.getHeight() - height) / 2;
        BufferedImage sample = image;
        if (width != image.getWidth() || height != image.getHeight()) {
            sample = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
            var graphics = sample.createGraphics();
            try {
                graphics.drawImage(image, 0, 0, width, height, left, top, left + width, top + height, null);
            } finally {
                graphics.dispose();
            }
        }
        var stars = detector.detectStars(sample);
        var brightest = stars.stream().sorted(Comparator.comparingDouble(StarPoint::brightness).reversed())
                .limit(20).map(s -> new StarPoint(s.x() + left, s.y() + top, s.brightness(), s.radius())).toList();
        return new StarField(image.getWidth(), image.getHeight(), brightest, detector.computeFocusScore(stars));
    }

    public Report plan(List<StarField> fields, Patch patch) {
        if (fields.isEmpty() || fields.size() > 256) throw new IllegalArgumentException("Supply 1 to 256 frames");
        var first = fields.getFirst();
        int reference = -1;
        for (int i = 0; i < fields.size(); i++) {
            var field = fields.get(i);
            if (field.width() != first.width() || field.height() != first.height())
                throw new IllegalArgumentException("Detector dimensions differ between exposures");
            if (field.stars().size() >= 3 && (reference < 0 || field.focus() > fields.get(reference).focus()))
                reference = i;
        }
        if (reference < 0) throw new IllegalArgumentException("No frame has three reference stars");
        if (patch.pixelsPerCell() < 1 || patch.width() < 1 || patch.height() < 1 ||
                (long) (patch.width() - 1) * patch.pixelsPerCell() >= first.width() ||
                (long) (patch.height() - 1) * patch.pixelsPerCell() >= first.height())
            throw new IllegalArgumentException("Monochrome patch does not fit the decoded image");
        Map<Integer, List<Integer>> exclusions = patch.exclusionsByFrame() == null ? Map.of() : patch.exclusionsByFrame();
        for (int id : exclusions.keySet())
            if (id < 0 || id >= fields.size()) throw new IllegalArgumentException("Unknown frame in exclusionsByFrame");
        var exposures = new ArrayList<Exposure>();
        var accepted = new ArrayList<Integer>();
        var rejected = new ArrayList<Integer>();
        for (int i = 0; i < fields.size(); i++) {
            FrameTransform transform = FrameTransform.identity();
            if (i != reference) {
                var result = registration.register(fields.get(reference).stars(), fields.get(i).stars());
                if (!result.accepted()) {
                    rejected.add(i);
                    continue;
                }
                transform = result.transform();
            }
            exposures.add(Exposure.registered(transform, patch.pixelsPerCell(), patch.toleranceInCells(), exclusions.get(i)));
            accepted.add(i);
        }
        var problem = new Problem(patch.width(), patch.height(), Boundary.CROP, patch.badSensorCells(),
                List.copyOf(exposures), patch.candidateExposures(), patch.testLossOfOne());
        return new Report(reference, List.copyOf(accepted), List.copyOf(rejected), problem,
                DitherCalibrationPlanner.evaluate(problem));
    }
}
