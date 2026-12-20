package com.photographer.focusstack.analysis.controller;

import com.photographer.focusstack.analysis.service.SeriesProcessor;
import com.photographer.focusstack.app.api.ApiPaths;
import com.photographer.focusstack.camera.service.FrameDataStore;
import com.photographer.focusstack.camera.service.FrameDataStore.OriginalFrame;
import com.photographer.focusstack.camera.service.StackingJobService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.util.FileSystemUtils;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

@RestController
@Tag(name = "Image series", description = "Local burst averaging and focus-plane analysis.")
@RequestMapping(ApiPaths.V1 + "/analysis")
public final class SeriesController {
    private final SeriesProcessor processor;
    private final StackingJobService jobs;
    private final FrameDataStore frames;

    public SeriesController(SeriesProcessor processor, StackingJobService jobs, FrameDataStore frames) {
        this.processor = processor;
        this.jobs = jobs;
        this.frames = frames;
    }

    @PostMapping(value = "/series", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "Process 2–48 uploaded frames or one stored job",
            description = "Choose BURST for RGB16 noise reduction, DEPTH or CONFIDENCE for relative focus maps, "
                    + "or REFOCUS with a one-based plane for an aligned sweep. Provide frames or jobId.")
    @ApiResponse(responseCode = "200", description = "Processed PNG or gzipped metric CSV with a metric request",
            content = @Content(mediaType = "image/png", schema = @Schema(type = "string", format = "binary")))
    @ApiResponse(responseCode = "400", description = "Invalid source, frame count, plane or processing budget")
    @ApiResponse(responseCode = "422", description = "Unable to process the supplied images")
    public void process(@RequestPart(value = "frames", required = false) List<MultipartFile> upload,
                        @RequestParam(required = false) String jobId,
                        @RequestParam(defaultValue = "BURST") SeriesProcessor.Mode mode,
                        @RequestParam(defaultValue = "1") int plane,
                        @RequestPart(value = "metric", required = false) SeriesProcessor.MetricRequest metric,
                        HttpServletResponse response) throws IOException {
        boolean stored = jobId != null && !jobId.isBlank();
        if (stored == (upload != null && !upload.isEmpty())) {
            response.sendError(400, "Provide one stored job or uploaded frames");
            return;
        }
        var ids = stored ? jobs.getJob(jobId).frames() : List.<String>of();
        int count = stored ? ids.size() : upload.size();
        if (count < 2 || count > 48) {
            response.sendError(400, "Provide 2 to 48 frames");
            return;
        }
        var directory = Files.createTempDirectory("series-");
        try {
            var originals = new ArrayList<OriginalFrame>();
            for (int i = 0; i < count; i++) {
                if (stored) {
                    var original = frames.getOriginalFrame(ids.get(i));
                    if (original == null) throw new IllegalArgumentException("Missing original");
                    originals.add(original);
                } else {
                    String name = "frame-" + i;
                    var path = directory.resolve(name);
                    upload.get(i).transferTo(path);
                    originals.add(new OriginalFrame(name, path));
                }
            }
            var output = directory.resolve("result.png");
            try {
                processor.process(originals, output, mode, plane, metric);
            } catch (IOException badImage) {
                response.sendError(422, "Unable to process series");
                return;
            }
            response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
            response.setContentType(metric == null ? MediaType.IMAGE_PNG_VALUE : "application/gzip");
            if (metric != null) response.setHeader(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=depth.csv.gz");
            response.setContentLengthLong(Files.size(output));
            Files.copy(output, response.getOutputStream());
        } catch (IllegalArgumentException invalid) {
            response.sendError(400, invalid.getMessage());
        } finally {
            FileSystemUtils.deleteRecursively(directory);
        }
    }
}
