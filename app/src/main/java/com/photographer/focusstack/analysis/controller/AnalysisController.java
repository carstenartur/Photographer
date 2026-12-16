package com.photographer.focusstack.analysis.controller;

import com.photographer.focusstack.app.api.ApiPaths;
import com.photographer.focusstack.analysis.dto.AnalyzeRequest;
import com.photographer.focusstack.analysis.dto.MotionResponse;
import com.photographer.focusstack.analysis.dto.SharpnessResponse;
import com.photographer.focusstack.analysis.service.FocusStackCoverage;
import com.photographer.focusstack.analysis.service.ImageJProcessor;
import com.photographer.focusstack.analysis.service.MotionDetector;
import com.photographer.focusstack.analysis.service.SharpnessAnalyzer;
import com.photographer.focusstack.analysis.service.StackingAdvisor;
import com.photographer.focusstack.common.analysis.AnalysisResult;
import com.photographer.focusstack.common.analysis.SharpnessMap;
import com.photographer.focusstack.common.model.QualityMode;
import com.photographer.focusstack.common.model.StackingParameters;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import tools.jackson.databind.ObjectMapper;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping({ApiPaths.V1 + "/analysis", ApiPaths.LEGACY + "/analysis"})
@Tag(name = "Analysis", description = "Image analysis, sharpness and motion endpoints.")
public class AnalysisController {

    private final SharpnessAnalyzer sharpnessAnalyzer;
    private final MotionDetector motionDetector;
    private final StackingAdvisor stackingAdvisor;
    private final ImageJProcessor imageJProcessor;
    private final ObjectMapper objectMapper;

    public AnalysisController(SharpnessAnalyzer sharpnessAnalyzer,
                              MotionDetector motionDetector,
                              StackingAdvisor stackingAdvisor,
                              ImageJProcessor imageJProcessor,
                              ObjectMapper objectMapper) {
        this.sharpnessAnalyzer = sharpnessAnalyzer;
        this.motionDetector = motionDetector;
        this.stackingAdvisor = stackingAdvisor;
        this.imageJProcessor = imageJProcessor;
        this.objectMapper = objectMapper;
    }

    @PostMapping(value = "/analyze", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "Analyze frame quality and advisories")
    public ResponseEntity<AnalysisResult> analyze(
            @RequestPart("image") MultipartFile image,
            @RequestPart(value = "previousFrame", required = false) MultipartFile previousFrame,
            @RequestPart(value = "request", required = false) String requestJson) throws IOException {

        byte[] imageData = image.getBytes();
        byte[] prevData = previousFrame != null ? previousFrame.getBytes() : null;

        AnalyzeRequest request;
        if (requestJson != null) {
            request = objectMapper.readValue(requestJson, AnalyzeRequest.class);
        } else {
            request = new AnalyzeRequest(
                    new StackingParameters(0, 1, 30, 0.05, true, QualityMode.BALANCED),
                    Collections.emptyList());
        }

        AnalysisResult result = stackingAdvisor.analyzeFrame(
                imageData, prevData, request.history(), request.parameters());

        return ResponseEntity.ok(result);
    }

    @PostMapping(value = "/sharpness", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "Compute sharpness score for uploaded image")
    public ResponseEntity<SharpnessResponse> sharpness(
            @RequestPart("image") MultipartFile image) throws IOException {
        byte[] data = image.getBytes();
        double score;
        if (imageJProcessor.isImageFile(data)) {
            score = imageJProcessor.calculateSharpness(data);
        } else {
            score = sharpnessAnalyzer.calculateSharpness(data);
        }
        return ResponseEntity.ok(new SharpnessResponse(score));
    }

    @PostMapping(value = "/motion", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "Detect motion between two frames")
    public ResponseEntity<MotionResponse> motion(
            @RequestPart("currentFrame") MultipartFile currentFrame,
            @RequestPart("previousFrame") MultipartFile previousFrame) throws IOException {
        byte[] currentData = currentFrame.getBytes();
        byte[] previousData = previousFrame.getBytes();
        MotionDetector.MotionResult result;
        if (imageJProcessor.isImageFile(currentData) && imageJProcessor.isImageFile(previousData)) {
            result = imageJProcessor.detectMotion(currentData, previousData, 0.15);
        } else {
            result = motionDetector.detectMotion(currentData, previousData);
        }
        return ResponseEntity.ok(new MotionResponse(
                result.motionScore(), result.motionDetected(), result.threshold()));
    }

    /**
     * Computes a block-wise sharpness map of an uploaded image.
     *
     * @param image     the image file to analyze
     * @param blockSize the block size in pixels (minimum 16)
     */
    @PostMapping(value = "/sharpness-map", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "Compute block-wise sharpness map")
    public ResponseEntity<?> sharpnessMap(
            @RequestPart("image") MultipartFile image,
            @RequestParam(value = "blockSize", defaultValue = "64") int blockSize) throws IOException {
        if (blockSize < 16) {
            return ResponseEntity.badRequest()
                    .body(Map.of("error", "blockSize must be at least 16"));
        }
        SharpnessMap map = imageJProcessor.createSharpnessMap(image.getBytes(), blockSize);
        return ResponseEntity.ok(map);
    }

    @PostMapping(value = "/focus-coverage", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "Measure spatial coverage and select a sufficient subset of an aligned focus stack")
    public ResponseEntity<?> focusCoverage(@RequestPart("images") List<MultipartFile> images,
            @RequestParam double threshold, @RequestParam(defaultValue = "64") int blockSize,
            @RequestParam(required = false) List<Integer> tiles,
            @RequestParam(defaultValue = "10000") int maxSearchNodes,
            @RequestParam(defaultValue = "ANY") ImageJProcessor.LineOrientation lineOrientation) throws IOException {
        if (images.isEmpty() || images.size() > FocusStackCoverage.MAX_FRAMES)
            return ResponseEntity.badRequest().body(Map.of("error", "Supply 1 to 48 registered images in acquisition order"));
        if (images.stream().mapToLong(MultipartFile::getSize).sum() > 256L * 1024 * 1024)
            return ResponseEntity.badRequest().body(Map.of("error", "Stack exceeds 256 MiB; crop or use fewer frames"));
        try {
            var maps = new ArrayList<FocusStackCoverage.FrameMap>(images.size());
            for (MultipartFile image : images) maps.add(imageJProcessor.coverageMap(image.getBytes(), blockSize, lineOrientation));
            return ResponseEntity.ok(FocusStackCoverage.evaluate(maps, threshold, tiles, maxSearchNodes));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    @GetMapping("/health")
    @Operation(summary = "Get analysis service health")
    public ResponseEntity<Map<String, String>> health() {
        return ResponseEntity.ok(Map.of(
                "status", "UP",
                "service", "analysis-service",
                "imageJVersion", imageJProcessor.getVersion(),
                "engine", "ImageJ"));
    }
}
