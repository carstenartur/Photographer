package com.photographer.focusstack.capture;

import com.photographer.focusstack.common.camera.*;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ExposureBracketTest {
    @Test
    void appliesAcknowledgedOffsetsRelativeToCurrentExposureAndRestoresIt() {
        var camera = new ExposingCamera();
        var result = new BracketCaptureService(camera).captureBracket("session", 3, 1, 10);
        assertEquals(List.of("set:-0.5", "capture:-0.5", "set:0.5", "capture:0.5",
                "set:1.5", "capture:1.5", "set:0.5"), camera.events);
        assertEquals(0.5, camera.ev);
        assertEquals(List.of(-1.0, 0.0, 1.0), result.frames().stream().map(f -> f.exposureValue()).toList());
    }

    @Test
    void rejectsUnsupportedEntireBracketBeforeAnyMutationOrCapture() {
        var camera = new ExposingCamera();
        assertThrows(IllegalArgumentException.class,
                () -> new BracketCaptureService(camera).captureBracket("session", 5, 2, 0));
        assertTrue(camera.events.isEmpty());
    }

    @Test
    void refusesUnacknowledgedSettingsAndRestoresAfterFailure() {
        var camera = new ExposingCamera();
        camera.ignoreWrites = true;
        assertThrows(IllegalStateException.class,
                () -> new BracketCaptureService(camera).captureBracket("session", 3, 1, 0));
        assertEquals(List.of("set:-0.5", "set:0.5"), camera.events);
    }

    @Test
    void preservesCaptureFailureAndRestoresInitialExposure() {
        var camera = new ExposingCamera();
        camera.failCapture = true;
        assertThrows(IllegalStateException.class,
                () -> new BracketCaptureService(camera).captureBracket("session", 3, 1, 0));
        assertEquals(0.5, camera.ev);
        assertEquals("set:0.5", camera.events.getLast());
    }

    @Test
    void cancellationBetweenFramesRestoresBeforeReturning() {
        var camera = new ExposingCamera();
        var checks = new AtomicInteger();
        assertThrows(CancellationException.class,
                () -> new BracketCaptureService(camera).captureBracket("session", 3, 1, 0,
                        () -> checks.incrementAndGet() > 1));
        assertEquals(0.5, camera.ev);
        assertEquals(1, camera.events.stream().filter(e -> e.startsWith("capture")).count());
    }

    @Test
    void backendWithoutExposureSupportCannotPretendToBracket() {
        var camera = new BasicCamera();
        assertThrows(UnsupportedOperationException.class,
                () -> new BracketCaptureService(camera).captureBracket("session", 3, 1, 0));
        assertEquals(0, camera.captures);
        new BracketCaptureService(camera).captureBracket("session", 1, 0, 0);
        assertEquals(1, camera.captures);
    }

    @Test
    void reportsFailedRestorationEvenWhenCaptureHasAlreadyFailed() {
        var camera = new ExposingCamera() {
            @Override public void setExposureCompensation(double value) {
                if (value == 0.5) throw new IllegalStateException("camera disconnected");
                super.setExposureCompensation(value);
            }
        };
        camera.failCapture = true;
        var failure = assertThrows(IllegalStateException.class,
                () -> new BracketCaptureService(camera).captureBracket("session", 3, 1, 0));
        assertEquals("capture failed", failure.getMessage());
        assertTrue(ExposureRestoreException.occurred(failure));
    }

    static class BasicCamera implements CameraBackend {
        int captures;
        public CameraInfo getInfo() { return null; }
        public LiveViewFrame getLiveView() { return null; }
        public void setFocus(FocusCommand command) { }
        public CameraState getState() { return null; }
        public boolean supports(Operation operation) { return true; }
        public CaptureResult capture() {
            captures++;
            return new CaptureResult("frame-" + captures, "frame.jpg", "unused", Instant.EPOCH, 0, 1, new byte[]{1});
        }
    }

    static class ExposingCamera extends BasicCamera implements ExposureCompensationProvider {
        final List<String> events = new ArrayList<>();
        double ev = 0.5;
        boolean ignoreWrites;
        boolean failCapture;
        public ExposureCompensationState getExposureCompensation() {
            return new ExposureCompensationState(ev, List.of(-1.5, -0.5, 0.5, 1.5, 2.5));
        }
        public void setExposureCompensation(double value) {
            events.add("set:" + value);
            if (!ignoreWrites) ev = value;
        }
        @Override public CaptureResult capture() {
            events.add("capture:" + ev);
            if (failCapture) throw new IllegalStateException("capture failed");
            return super.capture();
        }
    }
}
