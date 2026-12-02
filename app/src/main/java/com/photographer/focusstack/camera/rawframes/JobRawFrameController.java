package com.photographer.focusstack.camera.rawframes;

import com.photographer.focusstack.app.api.ApiPaths;
import jakarta.servlet.http.HttpServletResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import java.nio.file.Files;
import java.util.List;

@RestController
@Tag(name = "Job RAW frames", description = "Sensor and sample selection from originals belonging to a stack job")
@RequestMapping({ApiPaths.V1 + "/jobs/{id}/frames/{frameId}/raw-frames",
        ApiPaths.LEGACY + "/jobs/{id}/frames/{frameId}/raw-frames"})
public class JobRawFrameController {
    private final JobRawFrames frames;
    JobRawFrameController(JobRawFrames frames) { this.frames = frames; }

    @GetMapping
    @Operation(summary = "List addressable sensor tracks in a job capture")
    public JobRawFrames.Catalog describe(@PathVariable String id, @PathVariable String frameId) {
        return frames.describe(id, frameId);
    }

    @GetMapping("/samples")
    @Operation(summary = "List a bounded page of RAW sample descriptors")
    public List<JobRawFrames.Sample> samples(@PathVariable String id, @PathVariable String frameId,
            @RequestParam int track, @RequestParam(defaultValue = "0") int start, @RequestParam(defaultValue = "8") int limit) {
        return frames.samples(id, frameId, track, start, limit);
    }

    @GetMapping(value = "/{index}/preview", produces = MediaType.IMAGE_JPEG_VALUE)
    @Operation(summary = "Develop a selected RAW frame for display")
    public ResponseEntity<byte[]> preview(@PathVariable String id, @PathVariable String frameId,
            @PathVariable int index, @RequestParam int track, @RequestParam(defaultValue = "960") int size) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(frames.preview(id, frameId, track, index, size));
    }

    @GetMapping("/export")
    @Operation(summary = "Export selected sensor samples without modifying the CR3 original")
    public void export(@PathVariable String id, @PathVariable String frameId, @RequestParam int track,
            @RequestParam int first, @RequestParam int last, @RequestParam String format, HttpServletResponse response) {
        frames.export(id, frameId, track, first, last, format, (name, type, path) -> {
            response.setContentType(type);
            response.setContentLengthLong(Files.size(path));
            response.setHeader(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(name).build().toString());
            response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
            Files.copy(path, response.getOutputStream());
        });
    }

    @ExceptionHandler(JobRawFrames.Problem.class)
    public ProblemDetail problem(JobRawFrames.Problem e) { return ProblemDetail.forStatusAndDetail(e.status, e.getMessage()); }
}
