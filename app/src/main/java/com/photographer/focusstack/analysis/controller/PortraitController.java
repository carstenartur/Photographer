package com.photographer.focusstack.analysis.controller;

import com.photographer.focusstack.analysis.service.PortraitProcessor;
import com.photographer.focusstack.app.api.ApiPaths;
import com.photographer.focusstack.camera.service.FrameDataStore;
import com.photographer.focusstack.camera.service.FrameDataStore.OriginalFrame;
import com.photographer.focusstack.camera.service.StackingJobService;
import com.photographer.focusstack.face.analysis.PortraitFusion.InvalidPortrait;
import com.photographer.focusstack.face.analysis.PortraitFusion.Settings;
import com.photographer.focusstack.face.analysis.PortraitFace.Point;
import com.photographer.focusstack.face.analysis.PortraitFocusStack.Area;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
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
import java.util.Map;
import java.util.EnumMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

@RestController
@Tag(name = "Hyperreal Portrait", description = "Reference-guided portrait fusion on the local server.")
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
    @Operation(summary = "Create a portrait from 1–12 uploaded frames or one stored job",
            description = "Reference 0 selects automatically. A positive reference is a one-based frame number. "
                    + "Use focusStack=true for 2–12 focus positions at native size. "
                    + "For a fixed reference, supply optional targets as HAIR,320,60|LEFT_EAR,200,210.")
    @ApiResponse(responseCode = "200", description = "Reference PNG, portrait PNG and JSON report",
            content = @Content(mediaType = "application/zip", schema = @Schema(type = "string", format = "binary")))
    @ApiResponse(responseCode = "400", description = "Invalid settings, unusable inputs or insufficient subpixel shifts")
    public void portrait(@RequestPart(value = "frames", required = false) List<MultipartFile> upload,
                         @RequestParam(required = false) String jobId,
                         @RequestParam(defaultValue = "0") int reference,
                         @RequestParam(defaultValue = "35") int texture,
                         @RequestParam(defaultValue = "0") int light,
                         @RequestParam(defaultValue = "70") int blend,
                         @RequestParam(defaultValue = "false") boolean doubleSize,
                         @RequestParam(defaultValue = "false") boolean focusStack,
                         @RequestParam(defaultValue = "") String targets,
                         HttpServletResponse response) throws IOException {
        boolean stored = jobId != null && !jobId.isBlank();
        if (stored == (upload != null && !upload.isEmpty())) {
            throw new InvalidPortrait("Provide one stored job or uploaded frames");
        }
        var settings = new Settings(texture, light, blend, doubleSize, focusStack, markers(targets));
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
                    if (result.getColorModel().getComponentSize(0) == 16) image(zip, "portrait.tiff", result);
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

    private static Map<Area, Point> markers(String input) {
        var markers = new EnumMap<Area, Point>(Area.class);
        if (input.isEmpty()) return markers;
        if (input.length() > 320) throw new InvalidPortrait("Too many markers");
        try {
            for (String part : input.split("[|]", -1)) {
                String[] fields = part.split(",", -1);
                if (fields.length != 3 || markers.put(Area.valueOf(fields[0]),
                        new Point(Integer.parseInt(fields[1]), Integer.parseInt(fields[2]))) != null) {
                    throw new InvalidPortrait("Invalid marker");
                }
            }
        } catch (IllegalArgumentException ex) {
            throw new InvalidPortrait("Supply each marker once as NAME,x,y separated by |");
        }
        return markers;
    }

    @ExceptionHandler(InvalidPortrait.class)
    public ProblemDetail invalid(InvalidPortrait exception) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, exception.getMessage());
    }

    private static void image(ZipOutputStream zip, String name, BufferedImage image) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        if (!ImageIO.write(image, name.endsWith(".tiff") ? "TIFF" : "png", zip)) throw new IOException("Missing image writer");
        zip.closeEntry();
    }
}
