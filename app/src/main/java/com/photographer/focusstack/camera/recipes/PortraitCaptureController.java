package com.photographer.focusstack.camera.recipes;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.photographer.focusstack.analysis.service.PortraitProcessor;
import com.photographer.focusstack.camera.recipes.CaptureRecipeService.RunRecord;
import com.photographer.focusstack.face.analysis.PortraitFusion.InvalidPortrait;
import com.photographer.focusstack.camera.recipes.CaptureRecipeService.RunView;
import com.photographer.focusstack.camera.recipes.PortraitPlanner.Limits;
import com.photographer.focusstack.camera.recipes.PortraitPlanner.Plan;
import com.photographer.focusstack.camera.recipes.PortraitSequence.Grid;
import com.photographer.focusstack.camera.recipes.PortraitSequence.Spec;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.security.Principal;
import java.time.Duration;
import java.util.List;

@RestController
@Tag(name = "Hyperreal Portrait")
@RequestMapping("/api/v1/portrait-capture")
public final class PortraitCaptureController {
    private final CaptureRecipeService captures;
    private final PortraitProcessor processor;
    private final ObjectMapper json;
    // Keep only small numerical observations. Final capture must never wait for RAW decoding.
    private record PlanKey(String id, Limits limits) {}
    private record Reviewed(Plan plan, java.util.Map<String, Double> peaks, PortraitProcessor.Format format) {}
    private final Cache<PlanKey, Reviewed> reviewed = Caffeine.newBuilder()
            .maximumSize(100).expireAfterAccess(Duration.ofHours(2)).build();
    private final Cache<String, List<PortraitProcessor.Probe>> measured = Caffeine.newBuilder()
            .maximumSize(100).expireAfterAccess(Duration.ofHours(2)).build();

    public PortraitCaptureController(CaptureRecipeService captures, PortraitProcessor processor, ObjectMapper json) {
        this.captures = captures;
        this.processor = processor;
        this.json = json;
    }

    public record Calibration(String cameraId, int positions, int focusStep, List<Double> offsets, long settleMillis) {}
    public record FinalRequest(long maxMillis, int maxFrames, boolean confirmed, List<Integer> indices) {}

    @PostMapping("/calibrations")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(summary = "Start a calibration sweep with a transfer after every exposure")
    public RunView calibrate(Principal principal, @RequestBody Calibration request) {
        var grid = new Grid(request.positions(), request.focusStep(), request.offsets(), request.settleMillis());
        return captures.startPortrait(principal.getName(), request.cameraId(), Spec.calibration(grid));
    }

    @PostMapping("/calibrations/{id}/plan")
    @Operation(summary = "Measure test originals and select a bounded focus and exposure sequence without moving the camera")
    public Plan plan(Principal principal, @PathVariable String id, @RequestBody Limits limits) throws IOException {
        var run = captures.completedPortrait(principal.getName(), id, true);
        var key = new PlanKey(id, limits);
        var previous = reviewed.getIfPresent(key);
        if (previous != null) return previous.plan();
        var frames = originals(run);
        var observations = measured.getIfPresent(id);
        if (observations == null) {
            observations = processor.measure(frames);
            measured.put(id, List.copyOf(observations));
        }
        var peaks = PortraitPlanner.peaks(observations);
        var plan = PortraitPlanner.solve(run, observations, limits, indices -> {
            try {
                return processor.checkBurst(indices.stream().map(frames::get).toList(), peaks);
            } catch (InvalidPortrait unusable) {
                return List.of("UNUSABLE_REFERENCE");
            }
        });
        reviewed.put(key, new Reviewed(plan, peaks, processor.format(frames.getFirst())));
        return plan;
    }

    @PostMapping("/calibrations/{id}/final")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(summary = "Recheck the reviewed plan, then capture a fresh portrait under an exclusive camera lease")
    public RunView startFinal(Principal principal, @PathVariable String id, @RequestBody FinalRequest request) {
        var run = captures.completedPortrait(principal.getName(), id, true);
        var checked = reviewed.getIfPresent(new PlanKey(id, new Limits(request.maxMillis(), request.maxFrames())));
        if (checked == null) throw new ResponseStatusException(HttpStatus.CONFLICT, "Calculate the plan again");
        var plan = checked.plan();
        if (!request.confirmed() || !plan.ready() || !plan.indices().equals(request.indices())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Review the plan and confirm the calibrated start conditions");
        }
        var spec = new Spec(run.portrait().grid(), id, plan.indices(), request.maxMillis(), plan.baseEv(),
                run.portrait().cameraKey(), plan.deferred(), run.frames().getFirst().timing().preview(),
                checked.peaks(), checked.format());
        return captures.startPortrait(principal.getName(), run.cameraId(), spec);
    }

    @PostMapping(value = "/runs/{id}/render", produces = "application/zip")
    @Operation(summary = "Fuse only the fresh originals of a completed final series")
    public void render(Principal principal, @PathVariable String id, HttpServletResponse response) throws IOException {
        var run = captures.completedPortrait(principal.getName(), id, false);
        var bundle = Files.createTempFile("portrait-burst-", ".zip");
        try {
            var fresh = originals(run);
            if (!run.portrait().format().equals(processor.format(fresh.getFirst()))) {
                throw new InvalidPortrait("Image dimensions or recording format changed since calibration");
            }
            processor.renderBurst(fresh, bundle, json, run.portrait().expectedPeaks());
            response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
            response.setHeader(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=portrait-burst.zip");
            response.setContentType("application/zip");
            response.setContentLengthLong(Files.size(bundle));
            Files.copy(bundle, response.getOutputStream());
        } finally {
            Files.deleteIfExists(bundle);
        }
    }

    private List<PortraitProcessor.Shot> originals(RunRecord run) {
        var grid = run.portrait().grid();
        return run.frames().stream().map(frame -> new PortraitProcessor.Shot(
                captures.original(run.owner(), run.id(), frame.id()), grid.position(frame.timing().gridIndex()),
                frame.evOffset())).toList();
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ProblemDetail invalid(IllegalArgumentException failure) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, failure.getMessage());
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ProblemDetail conflict(ResponseStatusException failure) {
        return ProblemDetail.forStatusAndDetail(failure.getStatusCode(),
                failure.getReason() == null ? "Portrait run unavailable" : failure.getReason());
    }
}
