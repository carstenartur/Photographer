package com.photographer.focusstack.analysis.controller;

import com.photographer.focusstack.analysis.service.PortraitProcessor;
import com.photographer.focusstack.app.api.ApiPaths;
import com.photographer.focusstack.camera.service.FrameDataStore;
import com.photographer.focusstack.camera.service.FrameDataStore.OriginalFrame;
import com.photographer.focusstack.camera.service.StackingJobService;
import com.photographer.focusstack.face.analysis.PortraitFusion.InvalidPortrait;
import com.photographer.focusstack.face.analysis.PortraitFusion.Settings;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.util.FileSystemUtils;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.ObjectMapper;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

@RestController
@RequestMapping({ApiPaths.V1 + "/analysis", ApiPaths.LEGACY + "/analysis"})
public final class PortraitController {
    private final PortraitProcessor processor;
    private final StackingJobService jobs;
    private final FrameDataStore frames;
    private final ObjectMapper json;

    public PortraitController(PortraitProcessor processor, StackingJobService jobs, FrameDataStore frames, ObjectMapper json) {
        this.processor = processor;
        this.jobs = jobs;
        this.frames = frames;
        this.json = json;
    }

    @PostMapping(value = "/hyperreal-portrait", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public void portrait(@RequestPart(value = "frames", required = false) List<MultipartFile> upload,
                         @RequestParam(required = false) String jobId,
                         @RequestParam(defaultValue = "0") int reference,
                         @RequestParam(defaultValue = "35") int texture,
                         @RequestParam(defaultValue = "0") int light,
                         @RequestParam(defaultValue = "70") int blend,
                         @RequestParam(defaultValue = "false") boolean doubleSize,
                         HttpServletResponse response) throws IOException {
        boolean stored = jobId != null && !jobId.isBlank();
        if (stored == (upload != null && !upload.isEmpty())) {
            throw new InvalidPortrait("Provide one stored job or uploaded frames");
        }
        var settings = new Settings(texture, light, blend, doubleSize);
        var ids = stored ? jobs.getJob(jobId).frames() : List.<String>of();
        PortraitProcessor.validate(stored ? ids.size() : upload.size(), reference, settings);
        var directory = Files.createTempDirectory("portrait-");
        try {
            var originals = new ArrayList<OriginalFrame>();
            if (stored) {
                for (String id : ids) {
                    var frame = frames.getOriginalFrame(id);
                    if (frame == null) throw new InvalidPortrait("A stored original is missing");
                    originals.add(frame);
                }
            } else {
                for (var frame : upload) {
                    String name = "frame-" + originals.size();
                    var path = directory.resolve(name);
                    frame.transferTo(path);
                    originals.add(new OriginalFrame(name, path));
                }
            }
            // Finish validation and encoding before committing HTTP headers. Release the
            // decode lease before streaming to a potentially slow client.
            var bundle = directory.resolve("portrait.zip");
            try (var zip = new ZipOutputStream(Files.newOutputStream(bundle))) {
                zip.setLevel(0);
                processor.process(originals, reference, settings, (original, result, report) -> {
                    image(zip, "reference.png", original);
                    image(zip, "portrait.png", result);
                    zip.putNextEntry(new ZipEntry("report.json"));
                    zip.write(json.writeValueAsBytes(report));
                    zip.closeEntry();
                });
            }
            response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
            response.setHeader(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=hyperreal-portrait.zip");
            response.setContentType("application/zip");
            response.setContentLengthLong(Files.size(bundle));
            Files.copy(bundle, response.getOutputStream());
        } finally {
            FileSystemUtils.deleteRecursively(directory);
        }
    }

    @ExceptionHandler(InvalidPortrait.class)
    public ProblemDetail invalid(InvalidPortrait exception) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, exception.getMessage());
    }

    private static void image(ZipOutputStream zip, String name, BufferedImage image) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        if (!ImageIO.write(image, "png", zip)) throw new IOException("Missing PNG writer");
        zip.closeEntry();
    }
}
