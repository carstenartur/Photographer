package com.photographer.focusstack.camera.controller;

import com.photographer.focusstack.app.api.ApiPaths;
import com.photographer.focusstack.camera.backend.CalibrationExposure;
import com.photographer.focusstack.camera.backend.CalibrationExposure.Settings;
import com.photographer.focusstack.camera.service.DirectCameraControlExecutor;
import com.photographer.focusstack.common.camera.CameraBackend;
import com.photographer.focusstack.common.camera.CaptureResult;
import com.photographer.focusstack.common.camera.ProcessingCaptureProvider;
import com.photographer.focusstack.cr3.cli.CalibrationSeries;
import com.photographer.focusstack.cr3.cli.AdaptiveExposure;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.*;

import com.photographer.focusstack.camera.preview.CameraPreviewService;
import com.photographer.focusstack.camera.service.CalibrationProfiles;
import com.photographer.focusstack.camera.service.CalibrationProfiles.Key;
import com.photographer.focusstack.camera.session.CameraSessionConflictException;
import com.photographer.focusstack.common.camera.CameraInfo;
import java.io.IOException;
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

    private final CalibrationProfiles store;
    private final CameraPreviewService preview;

    public CalibrationController(DirectCameraControlExecutor control, CalibrationProfiles store, CameraPreviewService preview) {
        this.control = control;
        this.store = store;
        this.preview = preview;
    }

    public record Selection(boolean all, boolean adaptive, List<Double> apertures, List<Integer> positions) {}
    public record Options(double aperture, Set<Double> apertures, CalibrationExposure.Zoom zoom, Map<Integer,Double> focalLengths) {}
    public record Step(int iso, String speed, boolean dark, boolean last, int control, double aperture, Integer zoom) {
        boolean sameSetup(Step other) {
            return iso == other.iso && aperture == other.aperture && Objects.equals(zoom,other.zoom);
        }
    }
    public record Plan(UUID token, int iso, double aperture, String original, List<String> levels,
                       List<Integer> isos, List<Step> steps) {}
    public record Match(int iso, double aperture, CalibrationSeries.Profiles profiles) {}

    @Operation(summary = "Find the calibration profile for the current camera settings")
    @PostMapping("/current")
    public Match current(@PathVariable String id) throws IOException {
        var key = preview.calibrationKey(id);
        return key == null ? new Match(0, 0, null) : new Match(key.iso(), key.aperture(), store.find(key));
    }

    @Operation(summary = "List saved calibration revisions for this camera")
    @PostMapping("/library")
    public List<CalibrationProfiles.Summary> library(@PathVariable String id) throws IOException {
        return store.library(id);
    }

    public record Revision(String version) {}

    @Operation(summary = "Retrieve the profiles of a calibration revision")
    @PostMapping("/download")
    public CalibrationSeries.Profiles download(@PathVariable String id, @RequestBody Revision revision) throws IOException {
        return store.download(id, revision.version());
    }

    @Operation(summary = "Restore a saved calibration revision")
    @PostMapping("/restore")
    public List<CalibrationProfiles.Summary> restore(@PathVariable String id, @RequestBody Revision revision) throws IOException {
        store.restore(id, revision.version());
        return store.library(id);
    }

    public record Command(UUID token, int step) {}
    public record Result(String shutter, String first, String second, byte[] preview, CalibrationSeries.Profiles profiles, String rejection, int next) {}

    private final class Run {
        final String id;
        final String owner;
        final CameraBackend camera;
        final Settings original;
        final Plan plan;
        final Set<String> hashes = new HashSet<>();
        final CameraInfo device;
        final Integer originalZoom;
        final Map<Key, CalibrationSeries> series = new HashMap<>();
        volatile Instant expires = Instant.now().plusSeconds(900);
        int next;

        Run(String id, Principal owner, CameraBackend camera, Selection selection) {
            this.id = id;
            this.owner = owner == null ? null : owner.getName();
            this.camera = camera;
            var exposure = CalibrationExposure.forCamera(camera);
            original = exposure.settings();
            device = camera.getInfo();
            Key.of(id, device, original.iso(), original.aperture());
            var zoom = exposure.zoom();
            originalZoom = zoom == null ? null : zoom.value();
            var apertures = selection.apertures() == null || selection.apertures().isEmpty()
                    ? List.of(original.aperture()) : selection.apertures().stream().distinct().toList();
            var positions = selection.positions() == null || selection.positions().isEmpty()
                    ? Collections.singletonList(originalZoom) : selection.positions().stream().distinct().toList();
            var candidates = apertures.stream().allMatch(a -> a != null && a == original.aperture())
                    ? Set.of(original.aperture()) : exposure.apertures();
            if (apertures.stream().anyMatch(a -> a == null || a != original.aperture() && !candidates.contains(a))
                    || positions.stream().anyMatch(z -> !Objects.equals(z,originalZoom) && (z == null || zoom == null || !zoom.supports(z)))) {
                throw new IllegalArgumentException("Invalid lens selection");
            }
            boolean all = selection.all();
            var isos = all ? exposure.isoChoices().stream().filter(i -> i > 0).sorted().toList() : List.of(original.iso());
            if (!isos.contains(original.iso()) || isos.size() > 64 || (all && isos.size() < 2)) {
                throw new IllegalArgumentException("No usable manual ISO list. Try single ISO or CCAPI");
            }
            var steps = new ArrayList<Step>();
            var flats = new ArrayList<Step>();
            if ((long) isos.size() * apertures.size() * positions.size() > 128) {
                throw new IllegalArgumentException("Select at most 128 combinations per run");
            }
            for (var position : positions) for (double aperture : apertures) for (int iso : isos) {
                var key = Key.of(id, device, iso, aperture, position);
                double ratio = (isos.getLast() / (double) iso) * Math.pow(aperture / original.aperture(), 2);
                var speeds = all || aperture != original.aperture() ? shiftedLevels(original, ratio) : levels(original);
                if (selection.adaptive()) {
                    var grid = speeds;
                    try {
                        var previous = store.find(key);
                        speeds = AdaptiveExposure.select(grid.stream().map(CalibrationController::seconds).toList(), previous)
                                .stream().map(grid::get).toList();
                    } catch (IOException failure) {
                        throw new IllegalStateException("Cannot load prior sweep", failure);
                    }
                }
                steps.add(new Step(iso, speeds.getFirst(), true, false, -1, aperture, position));
                for (String speed : speeds) {
                    flats.add(new Step(iso, speed, false, speed.equals(speeds.getLast()), -1, aperture, position));
                }
                for (int i = 0; i < 3; i++) flats.add(new Step(iso, "", false, false, i, aperture, position));
                series.put(key, new CalibrationSeries());
            }
            steps.addAll(flats);
            plan = new Plan(UUID.randomUUID(), original.iso(), original.aperture(), original.shutter(),
                    levels(original), isos, List.copyOf(steps));
        }
    }

    static double seconds(String label) {
        if (label.matches("1/[1-9][0-9]{0,4}")) return 1.0 / Integer.parseInt(label.substring(2));
        String value = label.replace('"', '.');
        if (label.endsWith("\"")) value = label.substring(0, label.length()-1);
        return value.matches("[0-9]{1,2}([.][0-9]{1,2})?") ? Double.parseDouble(value) : 0;
    }

    static List<String> levels(Settings settings) {
        var values = range(settings, 1.0 / 2000, .25);
        if (values.size() < 9) throw new IllegalArgumentException("Need at least nine distinct shutter levels");
        return values;
    }

    static List<String> shiftedLevels(Settings settings, double ratio) {
        // Shift the shutter window toward longer exposures at low ISO. Keep at least nine pairs.
        double start = Math.min(ratio / 2000, .05);
        var values = range(settings, start, Math.min(8, .10 * ratio));
        return values.size() >= 9 ? values : levels(settings);
    }

    private static List<String> range(Settings settings, double start, double end) {
        var result = new ArrayList<String>();
        for (String speed : settings.choices().stream().sorted(Comparator.comparingDouble(CalibrationController::seconds)).toList()) {
            double t = seconds(speed);
            if (t >= start * .95 && t <= end && (result.isEmpty() || t >= seconds(result.getLast()) * 1.45)) result.add(speed);
        }
        return List.copyOf(result);
    }

    @Operation(summary = "Prepare calibration at the current ISO")
    @PostMapping("/plan")
    public Plan plan(@PathVariable String id, Principal owner) { return prepare(id, owner, new Selection(false,false,null,null)); }

    @Operation(summary = "Prepare calibration across supported ISO values")
    @PostMapping("/plan-all")
    public Plan planAll(@PathVariable String id, Principal owner) { return prepare(id, owner, new Selection(true,false,null,null)); }

    @Operation(summary = "List available calibration settings")
    @PostMapping("/options")
    public Options options(@PathVariable String id) {
        return withCamera(id, camera -> {
            var exposure = CalibrationExposure.forCamera(camera);
            var settings = exposure.settings();
            var zoom = exposure.zoom();
            var positions = new TreeMap<Integer,Double>();
            if (zoom != null) {
                var body = Key.of(id,camera.getInfo(),settings.iso(),settings.aperture()).body();
                try {
                    for (var entry : store.library(id)) {
                        if (entry.active() && entry.body().equals(body) && entry.zoom() != null
                                && zoom.supports(entry.zoom()) && entry.focalMm() > 0) {
                            positions.putIfAbsent(entry.zoom(),entry.focalMm());
                        }
                    }
                } catch (IOException failure) {
                    throw new IllegalStateException("Cannot read focal length measurements", failure);
                }
            }
            return new Options(settings.aperture(),exposure.apertures(),zoom,positions);
        });
    }

    @Operation(summary = "Prepare calibration for the selected settings")
    @PostMapping("/plan-selected")
    public Plan prepare(@PathVariable String id, Principal owner, @RequestBody Selection selection) {
        return register(withCamera(id, camera -> new Run(id, owner, camera, selection)));
    }

    private <T> T withCamera(String id, java.util.function.Function<CameraBackend,T> read) {
        // The retiring preview reader releases its lease after stopping the live stream.
        for (int attempt = 0; ; attempt++) {
            try {
                return control.withBackend(id,read);
            } catch (CameraSessionConflictException busy) {
                if (attempt >= 10) throw busy;
                pause(150);
            }
        }
    }

    private Plan register(Run run) {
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
                var pending = run.plan.steps().get(run.next);
                var key = Key.of(id, run.device, pending.iso(), pending.aperture(), pending.zoom());
                var series = run.series.get(key);
                var step = pending.control() < 0 ? pending : run.plan.steps().stream()
                        .filter(t -> t.sameSetup(pending) && !t.dark() && t.control() < 0)
                        .skip(series.controlIndex(pending.control())).findFirst().orElseThrow();
                var pair = control.withBackend(id, camera -> {
                    if (camera != run.camera || !run.device.id().equals(camera.getInfo().id())) throw new IllegalArgumentException("Camera connection changed");
                    return acquire(run, step);
                });

                CalibrationSeries.Profiles profiles = null;
                String rejection = null;
                run.next++;
                try {
                    series.add(pair.preview(), pair.a().imageData(), pair.b().imageData(),
                            step.iso(), step.aperture(), seconds(step.speed()));
                    if (pending.last()) series.fit(id);
                    if (pending.control() == 2) profiles = series.finish(id);
                } catch (IllegalArgumentException invalid) {
                    if (step.dark() || run.series.size() == 1) throw invalid;
                    rejection = Objects.requireNonNullElse(invalid.getMessage(), "Invalid measurement");
                    while (run.next < run.plan.steps().size() && run.plan.steps().get(run.next).sameSetup(step)) {
                        run.next++;
                    }
                }
                if (profiles != null) {
                    try {
                        store.save(key, profiles);
                    } catch (IOException failure) {
                        throw new IllegalStateException("Could not save calibration on the server", failure);
                    }
                }
                run.expires = Instant.now().plusSeconds(900);
                if (run.next == run.plan.steps().size()) runs.remove(command.token());
                return new Result(step.speed(), pair.a().fileName(), pair.b().fileName(), pair.preview(),
                        profiles, rejection, run.next);
            } catch (Exception failure) {
                runs.remove(command.token());
                if (failure instanceof RuntimeException runtime) throw runtime;
                throw new IllegalArgumentException("Unable to decode the CR3 pair or live image", failure);
            }
        }
    }

    private record Pair(byte[] preview, CaptureResult a, CaptureResult b) {}

    private static Pair acquire(Run run, Step step) {
        boolean dark = step.dark();
        String speed = step.speed();
        boolean changeIso = step.iso() != run.original.iso();
        boolean changeZoom = !Objects.equals(step.zoom(), run.originalZoom);
        boolean changeAv = changeZoom || step.aperture() != run.original.aperture();
        var target = new Settings(speed, step.iso(), step.aperture(), run.original.choices());
        var camera = run.camera;
        var exposure = CalibrationExposure.forCamera(camera);
        if (!run.original.equals(exposure.settings()) || !Objects.equals(run.originalZoom, position(exposure))) throw new IllegalArgumentException("Camera settings changed");
        try {
            if (dark) camera.stopLiveView();
            if (changeZoom) move(exposure, step.zoom());
            if (changeAv && exposure.settings().aperture() != step.aperture()) exposure.aperture(step.aperture());
            if (changeIso) {
                if (!exposure.isoChoices().contains(step.iso())) throw new IllegalArgumentException("ISO no longer available");
                exposure.iso(step.iso());
            }
            exposure.shutter(speed);
            verify(exposure, target, speed);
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
            verify(exposure, target, speed);
            var first = capture(run);
            verify(exposure, target, speed);
            return new Pair(preview, first, capture(run));
        } finally {
            try {
                try {
                    exposure.shutter(run.original.shutter());
                } finally {
                    try {
                        if (changeIso) exposure.iso(run.original.iso());
                    } finally {
                        try {
                            if (changeZoom) move(exposure,run.originalZoom);
                        } finally {
                            if (changeAv && exposure.settings().aperture() != run.original.aperture()) {
                                exposure.aperture(run.original.aperture());
                            }
                        }
                    }
                }
                verify(exposure, run.original, run.original.shutter());
            } catch (RuntimeException failure) {
                throw new IllegalArgumentException("Restore failed. Check aperture, zoom, ISO " + run.original.iso() + " and shutter " + run.original.shutter(), failure);
            }
        }
    }

    private static Integer position(CalibrationExposure exposure) {
        var zoom = exposure.zoom();
        return zoom == null ? null : zoom.value();
    }

    private static void move(CalibrationExposure exposure, int value) {
        exposure.zoom(value);
        for (int i = 0; i < 25; i++) {
            pause(200);
            if (Objects.equals(value, position(exposure))) return;
        }
        throw new IllegalArgumentException("Zoom position not confirmed");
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
