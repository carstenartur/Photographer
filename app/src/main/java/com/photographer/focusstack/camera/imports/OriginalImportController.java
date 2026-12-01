package com.photographer.focusstack.camera.imports;

import com.photographer.focusstack.app.api.ApiPaths;
import com.photographer.focusstack.camera.service.RawImagePreviewService;
import jakarta.servlet.http.HttpServletRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.*;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.util.WebUtils;

import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Semaphore;

@RestController
@Tag(name = "Original imports", description = "Owner-scoped local originals, transfer recovery and verified backup")
@RequestMapping({ApiPaths.V1, ApiPaths.LEGACY})
public final class OriginalImportController {
    private final OriginalImportService imports;
    private final RawImagePreviewService previews;
    private final Semaphore previewSlot = new Semaphore(1);

    OriginalImportController(OriginalImportService imports, RawImagePreviewService previews) {
        this.imports = imports;
        this.previews = previews;
    }

    public record Select(UUID itemId) {}

    @GetMapping("/cameras/{camera}/originals")
    @Operation(summary = "Browse a camera card with opaque continuation tokens")
    public OriginalImportService.Browse browse(@PathVariable String camera, @RequestParam(required = false) UUID cursor,
            Principal user, HttpServletRequest request) {
        return imports.browse(owner(user, request), camera, cursor);
    }

    @PostMapping(value = "/cameras/{camera}/imports", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Queue an original selected from the authenticated user's card listing")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public OriginalImportService.Status start(@PathVariable String camera, @RequestBody Select selection,
            Principal user, HttpServletRequest request) {
        return imports.start(owner(user, request), camera, selection.itemId());
    }

    @GetMapping("/imports")
    @Operation(summary = "List the current user's import history")
    public List<OriginalImportService.Status> history(Principal user, HttpServletRequest request) {
        return imports.history(owner(user, request));
    }

    @GetMapping("/imports/{id}")
    @Operation(summary = "Inspect original verification and independent backup progress")
    public OriginalImportService.Status status(@PathVariable UUID id, Principal user, HttpServletRequest request) {
        return imports.status(owner(user, request), id);
    }

    @PostMapping("/imports/{id}/retry")
    @Operation(summary = "Restart a failed or cancelled original transfer")
    public OriginalImportService.Status retry(@PathVariable UUID id, Principal user, HttpServletRequest request) {
        return imports.retry(owner(user, request), id);
    }

    @PostMapping("/imports/{id}/cancel")
    @Operation(summary = "Request cancellation of an owned original transfer")
    public OriginalImportService.Status cancel(@PathVariable UUID id, Principal user, HttpServletRequest request) {
        return imports.cancel(owner(user, request), id);
    }

    @PostMapping("/imports/{id}/backup-retry")
    @Operation(summary = "Retry secondary storage without invalidating the verified original")
    public OriginalImportService.Status retryBackup(@PathVariable UUID id, Principal user, HttpServletRequest request) {
        return imports.retryBackup(owner(user, request), id);
    }

    @GetMapping("/imports/{id}/original")
    @Operation(summary = "Download the unchanged verified original")
    public ResponseEntity<FileSystemResource> original(@PathVariable UUID id, Principal user, HttpServletRequest request) {
        String owner = owner(user, request);
        var file = new FileSystemResource(imports.original(owner, id));
        var job = imports.status(owner, id);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentLength(job.bytes())
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename(job.name(), StandardCharsets.UTF_8).build().toString()).body(file);
    }

    @GetMapping("/imports/{id}/preview")
    @Operation(summary = "Read an available embedded JPEG from a retained CR3 original")
    public ResponseEntity<byte[]> preview(@PathVariable UUID id, Principal user, HttpServletRequest request) {
        String owner = owner(user, request);
        var path = imports.original(owner, id);
        var job = imports.status(owner, id);
        if (!job.name().toUpperCase(java.util.Locale.ROOT).endsWith(".CR3")) throw unavailablePreview();
        if (!previewSlot.tryAcquire()) throw new ImportProblem(HttpStatus.TOO_MANY_REQUESTS, "PREVIEW_BUSY");
        try {
            var preview = previews.extractFilePreview(path, job.name());
            if (preview == null || preview.jpegBytes() == null) throw unavailablePreview();
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.IMAGE_JPEG)
                    .body(preview.jpegBytes());
        } finally {
            previewSlot.release();
        }
    }

    private static ImportProblem unavailablePreview() {
        return new ImportProblem(HttpStatus.NOT_FOUND, "PREVIEW_UNAVAILABLE");
    }

    @ExceptionHandler(ImportProblem.class)
    public ResponseEntity<Map<String, String>> problem(ImportProblem problem) {
        return ResponseEntity.status(problem.status).cacheControl(CacheControl.noStore())
                .body(Map.of("code", problem.getMessage(), "detail", problem.getMessage()));
    }

    private static String owner(Principal user, HttpServletRequest request) {
        if (user == null) throw new ImportProblem(HttpStatus.UNAUTHORIZED, "AUTHENTICATION_REQUIRED");
        String site = request.getHeader("Sec-Fetch-Site");
        try {
            if (!"cross-site".equals(site) && !"same-site".equals(site)
                    && WebUtils.isSameOrigin(new ServletServerHttpRequest(request))) return user.getName();
        } catch (IllegalArgumentException ignored) { }
        throw new ImportProblem(HttpStatus.FORBIDDEN, "CROSS_ORIGIN_REQUEST");
    }
}
