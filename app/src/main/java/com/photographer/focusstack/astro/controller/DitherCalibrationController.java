package com.photographer.focusstack.astro.controller;

import com.photographer.focusstack.analysis.service.ImageJProcessor;
import com.photographer.focusstack.app.api.ApiPaths;
import com.photographer.focusstack.astro.DitherCalibrationPlanner;
import com.photographer.focusstack.astro.RegisteredDitherStack;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping({ApiPaths.V1 + "/astro", ApiPaths.LEGACY + "/astro"})
@Tag(name = "Astro calibration", description = "Astronomical dither calibration planning.")
public class DitherCalibrationController {
    private final ImageJProcessor decoder;

    public DitherCalibrationController(ImageJProcessor decoder) {
        this.decoder = decoder;
    }

    @PostMapping("/dither-plan")
    @Operation(summary = "Compare masked dither plans using externally measured or proposed shifts")
    public ResponseEntity<?> plan(@RequestBody DitherCalibrationPlanner.Problem problem) {
        try {
            return ResponseEntity.ok(DitherCalibrationPlanner.evaluate(problem));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping(value = "/dither-plan/frames", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "Measure translations in an astronomical image sequence and rank additional dithers")
    public ResponseEntity<?> frames(@RequestPart("images") List<MultipartFile> images,
            @RequestPart("patch") RegisteredDitherStack.Patch patch) throws IOException {
        if (images.isEmpty() || images.size() > 256 || images.stream().mapToLong(MultipartFile::getSize).sum() > 256L * 1024 * 1024)
            return ResponseEntity.badRequest().body(Map.of("error", "Supply 1 to 256 exposures totalling at most 256 MiB"));
        try {
            var estimator = new RegisteredDitherStack();
            var fields = new ArrayList<RegisteredDitherStack.StarField>();
            for (var image : images) fields.add(estimator.extract(decoder.registrationImage(image.getBytes())));
            return ResponseEntity.ok(estimator.plan(fields, patch));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }
}
