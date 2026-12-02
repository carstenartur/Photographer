package com.photographer.focusstack.camera.rawframes;

import com.photographer.focusstack.camera.imports.ImportProblem;
import com.photographer.focusstack.camera.imports.OriginalImportService;
import com.photographer.focusstack.camera.recipes.CaptureRecipeService;
import com.photographer.focusstack.camera.service.FrameDataStore;
import jakarta.servlet.http.HttpServletResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.nio.file.Files;
import java.security.Principal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Owner-checked adapters for originals which are not members of a stack job. */
@RestController
@Tag(name = "Owned RAW frames", description = "RAW inspection of the current user's imported and recipe originals")
@RequestMapping({"/api/v1/imports/{importId}/raw-frames",
        "/api/v1/capture-recipes/runs/{runId}/frames/{frameId}/raw-frames"})
public final class OwnedRawFrameController {
    private final JobRawFrames frames;
    private final OriginalImportService imports;
    private final CaptureRecipeService recipes;

    public OwnedRawFrameController(JobRawFrames frames, OriginalImportService imports, CaptureRecipeService recipes) {
        this.frames = frames;
        this.imports = imports;
        this.recipes = recipes;
    }

    private FrameDataStore.OriginalFrame original(Principal principal, Map<String, String> path) {
        if (path.containsKey("importId")) {
            UUID id;
            try { id = UUID.fromString(path.get("importId")); }
            catch (IllegalArgumentException invalid) { throw new ResponseStatusException(HttpStatus.NOT_FOUND); }
            var file = imports.original(principal.getName(), id);
            return new FrameDataStore.OriginalFrame(imports.status(principal.getName(), id).name(), file);
        }
        return recipes.original(principal.getName(), path.get("runId"), path.get("frameId"));
    }

    @GetMapping
    @Operation(summary = "List addressable sensors in an owned retained original")
    public JobRawFrames.Catalog describe(Principal principal, @PathVariable Map<String, String> path) {
        return frames.describe(original(principal, path));
    }

    @GetMapping("/samples")
    @Operation(summary = "Read a bounded page of selected sensor sample descriptors")
    public List<JobRawFrames.Sample> samples(Principal principal, @PathVariable Map<String, String> path,
                                            @RequestParam int track, @RequestParam(defaultValue = "0") int start,
                                            @RequestParam(defaultValue = "8") int limit) {
        return frames.samples(original(principal, path), track, start, limit);
    }

    @GetMapping(value = "/{index}/preview", produces = MediaType.IMAGE_JPEG_VALUE)
    @Operation(summary = "Develop a selected owned RAW frame for display")
    public ResponseEntity<byte[]> preview(Principal principal, @PathVariable Map<String, String> path,
                                          @PathVariable int index, @RequestParam int track,
                                          @RequestParam(defaultValue = "960") int size) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header("X-Content-Type-Options", "nosniff")
                .body(frames.preview(original(principal, path), track, index, size));
    }

    @GetMapping("/export")
    @Operation(summary = "Export a selected owned frame or bounded range in an eligible output format")
    public void export(Principal principal, @PathVariable Map<String, String> path, @RequestParam int track,
                       @RequestParam int first, @RequestParam int last, @RequestParam String format,
                       HttpServletResponse response) {
        frames.export(original(principal, path), track, first, last, format, (name, type, file) -> {
            response.setContentType(type);
            response.setContentLengthLong(Files.size(file));
            response.setHeader(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(name).build().toString());
            response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
            response.setHeader("X-Content-Type-Options", "nosniff");
            Files.copy(file, response.getOutputStream());
        });
    }

    @ExceptionHandler(JobRawFrames.Problem.class)
    public ProblemDetail rawFailure(JobRawFrames.Problem failure) {
        return ProblemDetail.forStatusAndDetail(failure.status(), failure.getMessage());
    }

    @ExceptionHandler(ImportProblem.class)
    public ProblemDetail importFailure(ImportProblem failure) {
        return ProblemDetail.forStatusAndDetail(failure.status(), failure.getMessage());
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ProblemDetail ownerFailure(ResponseStatusException failure) {
        return ProblemDetail.forStatusAndDetail(failure.getStatusCode(), "The requested original is unavailable");
    }
}
