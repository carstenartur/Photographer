package com.photographer.focusstack.camera.preview;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.UUID;

@RestController
@Tag(name = "Shared camera preview", description = "Bounded preview demand under physical camera ownership")
@RequestMapping({"/api/v1/cameras/{id}/preview", "/obs/frames/{id}"})
public class PreviewFrames {
    private final CameraPreviewService previews;
    public PreviewFrames(CameraPreviewService previews) { this.previews = previews; }

    @PostMapping
    @Operation(summary = "Renew viewer demand and receive the latest distinct preview frame")
    public ResponseEntity<byte[]> poll(@PathVariable String id, @RequestParam UUID viewer,
                                       @RequestParam(defaultValue="") String after, Principal user) {
        var result = previews.poll(id, user.getName() + "/" + viewer, after);
        var status = switch (result.state()) {
            case "live" -> HttpStatus.OK;
            case "waiting", "stale" -> HttpStatus.ACCEPTED;
            case "unchanged" -> HttpStatus.NO_CONTENT;
            case "busy" -> HttpStatus.CONFLICT;
            case "unsupported" -> HttpStatus.UNPROCESSABLE_CONTENT;
            default -> HttpStatus.SERVICE_UNAVAILABLE;
        };
        var response = ResponseEntity.status(status).header("Cache-Control", "private, no-store")
                .header("X-Content-Type-Options", "nosniff").header("X-Preview-State", result.state());
        if (result.frame() == null) return response.build();
        return response.header("Content-Type", result.frame().contentType())
                .header("X-Frame-Sequence", result.sequence()).body(result.frame().data());
    }

    @DeleteMapping
    @Operation(summary = "Detach an authenticated preview viewer")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void detach(@PathVariable String id, @RequestParam UUID viewer, Principal user) {
        previews.detach(id, user.getName() + "/" + viewer);
    }
}
