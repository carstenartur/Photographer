package com.photographer.focusstack.camera.controller;

import com.photographer.focusstack.app.api.ApiPaths;
import com.photographer.focusstack.camera.backend.CalibrationExposure;
import com.photographer.focusstack.camera.backend.CalibrationExposure.Settings;
import com.photographer.focusstack.camera.service.DirectCameraControlExecutor;
import com.photographer.focusstack.common.camera.CameraBackend;
import com.photographer.focusstack.common.camera.CaptureResult;
import com.photographer.focusstack.common.camera.ProcessingCaptureProvider;
import com.photographer.focusstack.cr3.cli.CalibrationSeries;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.*;

import java.security.MessageDigest;
import java.security.Principal;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

@Tag(name = "Camera calibration")
@RestController
@RequestMapping({ApiPaths.V1 + "/cameras/{id}/calibration", ApiPaths.LEGACY + "/cameras/{id}/calibration"})
public class CalibrationController {
    private final DirectCameraControlExecutor control;
    private final Map<UUID, Run> runs = new ConcurrentHashMap<>();

    public CalibrationController(DirectCameraControlExecutor control) { this.control = control; }

    public record Plan(UUID token, int iso, double aperture, String original, List<String> levels) {}
    public record Command(UUID token, int step) {}
    public record Result(String shutter, String first, String second, byte[] preview, CalibrationSeries.Profiles profiles) {}

    private static final class Run {
        final String id;
        final String owner;
        final CameraBackend camera;
        final Settings original;
        final Plan plan;
        final Set<String> hashes = new HashSet<>();
        final CalibrationSeries series = new CalibrationSeries();
        volatile Instant expires = Instant.now().plusSeconds(900);
        int next;

        Run(String id, Principal owner, CameraBackend camera) {
            this.id = id;
            this.owner = owner == null ? null : owner.getName();
            this.camera = camera;
            original = CalibrationExposure.forCamera(camera).settings();
            plan = new Plan(UUID.randomUUID(), original.iso(), original.aperture(), original.shutter(), levels(original));
        }
    }

    static List<String> levels(Settings settings) {
        var levels = new ArrayList<String>();
        // Allow both half- and third-stop bodies, retaining roughly two thirds of a stop.
        for (int d : settings.choices().stream().filter(s -> s.matches("1/[1-9][0-9]{0,3}"))
                .map(s -> Integer.parseInt(s.substring(2))).sorted(Comparator.reverseOrder()).toList()) {
            if (d >= 4 && d <= 2000 && (levels.isEmpty() || denominator(levels.getLast()) >= 1.45*d)) {
                levels.add("1/" + d);
            }
        }
        if (levels.size() < 9) throw new IllegalArgumentException("Need at least nine distinct shutter levels");
        return List.copyOf(levels);
    }

    private static int denominator(String speed) { return Integer.parseInt(speed.substring(2)); }

    @Operation(summary = "Prepare calibration at the current ISO")
    @PostMapping("/plan")
    public Plan plan(@PathVariable String id, Principal owner) {
        var run = control.withBackend(id, camera -> new Run(id, owner, camera));
        synchronized (runs) {
            runs.values().removeIf(r -> r.expires.isBefore(Instant.now()));
            if (runs.size() >= 32) throw new IllegalArgumentException("Too many active calibration plans");
            runs.put(run.plan.token(), run);
        }
        return run.plan;
    }

    private Run lookup(String id, Principal owner, Command command) {
        var run = command.token() == null ? null : runs.get(command.token());
        if (run == null || !run.id.equals(id) || !Objects.equals(run.owner,
                owner == null ? null : owner.getName()) || run.expires.isBefore(Instant.now())) {
            throw new IllegalArgumentException("Calibration expired or unavailable. Start a new series");
        }
        return run;
    }

    @Operation(summary = "Cancel a calibration run")
    @PostMapping("/cancel")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void cancel(@PathVariable String id, Principal owner, @RequestBody Command command) {
        var run = lookup(id, owner, command);
        runs.remove(command.token(), run);
    }

    @Operation(summary = "Capture the next live view and CR3 pair")
    @PostMapping("/pair")
    public Result pair(@PathVariable String id, Principal owner, @RequestBody Command command) {
        var run = lookup(id, owner, command);
        synchronized (run) {
            if (run.next != command.step() || runs.get(command.token()) != run) {
                throw new IllegalArgumentException("This pair is no longer pending");
            }
            try {
                var levels = run.plan.levels();
                boolean dark = run.next == 0;
                String speed = levels.get(Math.max(0, run.next - 1));
                var pair = control.withBackend(id, camera -> {
                    if (camera != run.camera) throw new IllegalArgumentException("Camera connection changed");
                    return acquire(run, speed, dark);
                });
                run.series.add(pair.preview(), pair.a().imageData(), pair.b().imageData(),
                        run.plan.iso(), run.plan.aperture(), 1.0 / denominator(speed));
                var profiles = run.next == levels.size() ? run.series.finish(id) : null;
                run.next++;
                run.expires = Instant.now().plusSeconds(900);
                if (profiles != null) runs.remove(command.token());
                return new Result(speed, pair.a().fileName(), pair.b().fileName(), pair.preview(), profiles);
            } catch (Exception failure) {
                runs.remove(command.token());
                if (failure instanceof RuntimeException runtime) throw runtime;
                throw new IllegalArgumentException("Unable to decode the CR3 pair or live image", failure);
            }
        }
    }

    private record Pair(byte[] preview, CaptureResult a, CaptureResult b) {}

    private static Pair acquire(Run run, String speed, boolean dark) {
        var camera = run.camera;
        var exposure = CalibrationExposure.forCamera(camera);
        if (!run.original.equals(exposure.settings())) throw new IllegalArgumentException("Camera settings changed");
        try {
            if (dark) camera.stopLiveView();
            exposure.shutter(speed);
            verify(exposure, run.original, speed);
            byte[] preview = null;
            if (!dark) {
                try {
                    camera.getLiveView();
                    pause(700);
                    preview = camera.getLiveView().data();
                    if (preview == null || preview.length == 0) throw new IllegalArgumentException("Empty live image");
                } finally {
                    camera.stopLiveView();
                }
            }
            verify(exposure, run.original, speed);
            var first = capture(run);
            verify(exposure, run.original, speed);
            return new Pair(preview, first, capture(run));
        } finally {
            try {
                exposure.shutter(run.original.shutter());
                verify(exposure, run.original, run.original.shutter());
            } catch (RuntimeException failure) {
                throw new IllegalArgumentException("Restore failed. Check shutter speed " + run.original.shutter(), failure);
            }
        }
    }

    private static void verify(CalibrationExposure exposure, Settings original, String speed) {
        for (int i = 0; i < 10; i++) {
            var current = exposure.settings();
            if (current.iso() == original.iso() && current.aperture() == original.aperture()
                    && speed.equals(current.shutter())) return;
            pause(120);
        }
        throw new IllegalArgumentException("Camera did not confirm ISO, aperture and shutter " + speed);
    }

    private static void pause(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Calibration interrupted", stopped);
        }
    }

    private static CaptureResult capture(Run run) {
        var shot = ProcessingCaptureProvider.capture(run.camera);
        if (shot == null || shot.fileName() == null || !shot.fileName().toLowerCase(Locale.ROOT).endsWith(".cr3")
                || shot.imageData() == null || shot.imageData().length == 0) {
            throw new IllegalArgumentException("No CR3 returned. Enable RAW capture and original downloads");
        }
        try {
            var hash = MessageDigest.getInstance("SHA-256").digest(shot.imageData());
            if (!run.hashes.add(HexFormat.of().formatHex(hash))) throw new IllegalArgumentException("Repeated CR3");
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
        return shot;
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ProblemDetail rejected(IllegalArgumentException failure) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, failure.getMessage());
    }
}
