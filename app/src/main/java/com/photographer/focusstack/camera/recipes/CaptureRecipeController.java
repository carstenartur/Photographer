package com.photographer.focusstack.camera.recipes;

import com.photographer.focusstack.camera.service.DirectCameraControlExecutor;
import com.photographer.focusstack.capture.CaptureRecipe;
import com.photographer.focusstack.common.camera.ExposureCompensationProvider;
import com.photographer.focusstack.common.camera.ExposureCompensationState;
import com.photographer.focusstack.common.camera.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.util.List;

@RestController
@Tag(name = "Capture recipes", description = "Saved owner-scoped capture sequences, durable history and original downloads")
@RequestMapping("/api/v1/capture-recipes")
public final class CaptureRecipeController {
    private final CaptureRecipeService service;
    private final DirectCameraControlExecutor cameras;

    public CaptureRecipeController(CaptureRecipeService service, DirectCameraControlExecutor cameras) {
        this.service = service;
        this.cameras = cameras;
    }

    public record Start(String cameraId) { }
    public record Capabilities(boolean focus, ExposureCompensationState exposure, String exposureStatus) { }

    @GetMapping
    @io.swagger.v3.oas.annotations.Operation(summary = "List the current user's saved capture recipes")
    public List<CaptureRecipeService.SavedRecipe> definitions(Principal principal) {
        return service.listRecipes(principal.getName());
    }

    @PostMapping
    @io.swagger.v3.oas.annotations.Operation(summary = "Save a recipe without releasing the shutter")
    @ResponseStatus(HttpStatus.CREATED)
    public CaptureRecipeService.SavedRecipe save(Principal principal, @RequestBody CaptureRecipe recipe) {
        return service.save(principal.getName(), recipe);
    }

    @DeleteMapping("/{id}")
    @io.swagger.v3.oas.annotations.Operation(summary = "Delete an owned recipe definition")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(Principal principal, @PathVariable String id) {
        service.deleteRecipe(principal.getName(), id);
    }

    @PostMapping("/{id}/runs")
    @io.swagger.v3.oas.annotations.Operation(summary = "Start a bounded recipe under exclusive camera ownership")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public CaptureRecipeService.RunView start(Principal principal, @PathVariable String id, @RequestBody Start request) {
        return service.start(principal.getName(), id, request.cameraId());
    }

    @GetMapping("/runs")
    @io.swagger.v3.oas.annotations.Operation(summary = "List the current user's recent recipe runs")
    public List<CaptureRecipeService.RunView> history(Principal principal) {
        return service.listRuns(principal.getName());
    }

    @GetMapping("/runs/{id}")
    @io.swagger.v3.oas.annotations.Operation(summary = "Inspect recipe progress and retained original membership")
    public CaptureRecipeService.RunView status(Principal principal, @PathVariable String id) {
        return service.get(principal.getName(), id);
    }

    @PostMapping("/runs/{id}/cancel")
    @io.swagger.v3.oas.annotations.Operation(summary = "Cancel a recipe cooperatively and restore its original exposure")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void cancel(Principal principal, @PathVariable String id) {
        service.cancel(principal.getName(), id);
    }

    @GetMapping("/runs/{id}/frames/{frameId}/original")
    @io.swagger.v3.oas.annotations.Operation(summary = "Download a recipe capture's unchanged original")
    public ResponseEntity<Resource> original(Principal principal, @PathVariable String id, @PathVariable String frameId) {
        var original = service.original(principal.getName(), id, frameId);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.APPLICATION_OCTET_STREAM)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename(original.fileName(), StandardCharsets.UTF_8).build().toString())
                .header("X-Content-Type-Options", "nosniff").body(new FileSystemResource(original.path()));
    }

    @GetMapping("/capabilities/{cameraId}")
    @io.swagger.v3.oas.annotations.Operation(summary = "Inspect current supported exposure values and relative focus control")
    public Capabilities capabilities(@PathVariable String cameraId) {
        return cameras.withBackend(cameraId, backend -> {
            boolean focus = backend.supports(Operation.FOCUS_CONTROL);
            if (!(backend instanceof ExposureCompensationProvider exposure)) {
                return new Capabilities(focus, null, "UNSUPPORTED");
            }
            try { return new Capabilities(focus, exposure.getExposureCompensation(), "AVAILABLE"); }
            catch (UnsupportedOperationException unavailable) { return new Capabilities(focus, null, "MODE_UNAVAILABLE"); }
        });
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<ProblemDetail> statusFailure(ResponseStatusException failure) {
        var problem = ProblemDetail.forStatusAndDetail(failure.getStatusCode(),
                "The requested recipe operation is unavailable");
        return ResponseEntity.status(failure.getStatusCode()).body(problem);
    }
}
