package com.photographer.focusstack.capture;

import com.photographer.focusstack.common.camera.CameraBackend;
import com.photographer.focusstack.common.camera.CaptureResult;
import com.photographer.focusstack.common.camera.ProcessingCaptureProvider;
import com.photographer.focusstack.common.model.BracketSet;
import com.photographer.focusstack.common.model.CaptureFrame;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.function.UnaryOperator;
import java.util.stream.IntStream;

/**
 * Service for capturing bracket sets (exposure series) using a CameraBackend.
 * Each bracket set contains multiple frames at different exposure values.
 */
public class BracketCaptureService {

    private final CameraBackend cameraBackend;
    private final UnaryOperator<CaptureResult> captureSink;
    private final boolean preferRaw;

    public BracketCaptureService(CameraBackend cameraBackend) {
        this(cameraBackend, UnaryOperator.identity());
    }

    public BracketCaptureService(CameraBackend cameraBackend, UnaryOperator<CaptureResult> captureSink) {
        this(cameraBackend, captureSink, false);
    }

    public BracketCaptureService(CameraBackend cameraBackend, UnaryOperator<CaptureResult> captureSink, boolean preferRaw) {
        this.cameraBackend = Objects.requireNonNull(cameraBackend);
        this.captureSink = Objects.requireNonNull(captureSink);
        this.preferRaw = preferRaw;
    }

    public BracketSet captureBracket(String sessionId, int bracketCount, double evStep, int startIndex,
                                     BooleanSupplier cancelled) {
        validate(bracketCount, evStep, startIndex);
        Objects.requireNonNull(cancelled);
        String bracketSetId = UUID.randomUUID().toString();
        List<CaptureFrame> frames = new ArrayList<>();
        Instant capturedAt = Instant.now();
        var offsets = IntStream.range(0, bracketCount)
                .mapToObj(i -> calculateEvOffset(i, bracketCount, evStep)).toList();
        try (var exposure = new ExposureSequence(cameraBackend, offsets)) {
            for (int i = 0; i < bracketCount; i++) {
                if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) {
                    throw new CancellationException("Capture sequence cancelled");
                }
                exposure.apply(i);
                CaptureResult result = captureSink.apply(preferRaw
                        ? ProcessingCaptureProvider.capture(cameraBackend) : cameraBackend.capture());
                Map<String, String> metadata = new HashMap<>();
                metadata.put("bracketSetId", bracketSetId);
                metadata.put("bracketIndex", String.valueOf(i));
                metadata.put("evOffset", String.valueOf(offsets.get(i)));
                if (exposure.absoluteEv(i) != null) {
                    metadata.put("exposureCompensationEv", String.valueOf(exposure.absoluteEv(i)));
                }
                frames.add(new CaptureFrame(result.imageId(), sessionId, result.fileName(),
                        result.filePath(), result.capturedAt(), offsets.get(i), startIndex + i, metadata));
            }
        }
        return new BracketSet(bracketSetId, sessionId, capturedAt, frames, null);
    }

    /**
     * Captures a bracket set with the specified number of frames and EV step.
     *
     * @param sessionId    the parent session ID
     * @param bracketCount number of exposures in the bracket (e.g. 3 for -1, 0, +1)
     * @param evStep       exposure value step between brackets
     * @param startIndex   sequence start index for frame numbering
     * @return the captured bracket set
     */
    public BracketSet captureBracket(String sessionId, int bracketCount, double evStep, int startIndex) {
        return captureBracket(sessionId, bracketCount, evStep, startIndex, () -> false);
    }

    private static void validate(int count, double step, int start) {
        if (count < 1 || count > 31 || !Double.isFinite(step) || step < 0 || step > 10
                || start < 0 || start > Integer.MAX_VALUE - count) {
            throw new IllegalArgumentException("Invalid exposure bracket");
        }
    }

    /**
     * Calculates the EV offset for a given bracket index.
     * For 3 brackets with step 1.0: -1.0, 0.0, +1.0
     * For 5 brackets with step 0.5: -1.0, -0.5, 0.0, +0.5, +1.0
     */
    static double calculateEvOffset(int index, int bracketCount, double evStep) {
        double center = (bracketCount - 1) / 2.0;
        return (index - center) * evStep;
    }
}
