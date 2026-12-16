# REST API Reference

## Local bird observer

These authenticated endpoints operate the local bird trigger in the existing Observer.
They have equivalent temporary `/api/observer/...` aliases under the version policy below.

| Method | v1 path | Purpose |
|---|---|---|
| GET | `/api/v1/observer/live` | Atomic status and analysed preview with normalized full-frame detection boxes |
| POST | `/api/v1/observer/live/start` | Start preview only; `armed: true` is rejected |
| PUT | `/api/v1/observer/live/settings` | Update the current camera's settings and explicitly arm/disarm |
| POST | `/api/v1/observer/live/stop` | Idempotently stop; may return `STOPPING` while a committed camera operation drains |
| GET | `/api/v1/observer/events/{id}/image` | JPEG event preview, with legacy best-image fallback |
| GET | `/api/v1/observer/events/{id}/original` | Unchanged original photo as an attachment, including RAW |

Start/settings request:

```json
{
  "cameraId": "your-camera-profile-id",
  "armed": false,
  "settings": {
    "roi": {"x": 0, "y": 0, "width": 1, "height": 1, "label": "observation"},
    "minConfidence": 0.5,
    "minArea": 0.0025,
    "intervalMs": 500,
    "repeatSeconds": 5,
    "absenceSeconds": 3
  }
}
```

Start may omit settings to use defaults. Settings updates require a full valid settings
object and the same camera ID; stop before switching cameras. The stop request can be `{}`.
Malformed/out-of-frame settings return 400. Invalid lifecycle transitions return 409.
Camera startup/capability/lease errors can arrive asynchronously in the returned status;
`running` and `phase` must be checked, not just the POST response code.

Status fields are `running`, `armed`, `phase`, `cameraId`, `model`, `modelAvailable`,
`modelError`, `settings`, `captureCount`, `framesAnalyzed`, `skippedFrames`, `frameAgeMs`,
`inferenceMs`, `lastCaptureAt`, `lastEventId`, `error`, and `preview`. Phase is one of
`STOPPED`, `STARTING`, `OBSERVING`, `CAPTURING`, `STOPPING`, or `ERROR`. Nullable timing and
preview fields mean no corresponding measurement/image exists yet. `captureCount` counts
returned captures; `lastEventId` is set only after photo storage and event persistence.

The preview contains `sequence`, ISO `timestamp`, `width`, `height`, base64 JPEG
`imageData` (without a data-URL prefix), and `boundingBoxes`. Boxes have normalized
`x`, `y`, `width`, `height`, `label`, and `confidence`. Image and boxes refer to the same
analysed frame. `inferenceMs` is provider execution time, not camera-to-shutter latency.

Saved events retain the original in `bestImagePath`/`bestImageFileName`, a separate
`previewImagePath`, and `previewSource` (`capture` or `live-view-at-trigger`).
`aiResult.boundingBoxesJson` contains the trigger-frame boxes. Only the live-view fallback
is the same image as those boxes; callers must not overlay them on a later photo.

See [operation and limitations](developer/operations.md#local-bird-observer).

## Version contract

The canonical public REST contract is **v1** under `/api/v1/**`. The React client,
examples and new automation must use this prefix. Deployments may override the complete
base with `VITE_API_URL`; an override therefore includes the version prefix.

The previous unversioned `/api/**` routes remain temporary compatibility aliases. Each
alias and its `/api/v1/**` counterpart are mapped to the same controller method, DTOs,
validation, authorization, error handler and binary response path. Business logic is not
copied. The `legacy-compat` OpenAPI group marks these operations as deprecated.

Path versioning was selected instead of vendor media types because this is primarily a
local/self-hosted HTTP API with browser clients, ordinary download URLs and shell
automation. A visible path boundary is easier to configure, cache, link and inspect.
Vendor media types remain available for endpoint-specific representation negotiation,
but they are not the API-version selector.

### Compatibility and removal policy

Within v1, additive optional response fields, new optional request fields, new endpoints
and additional enum values with documented fallback behavior are compatible changes.
Removing or renaming fields/endpoints, changing field meaning or type, tightening a
previously accepted request, changing authorization semantics, changing the documented
error shape, or changing a binary media contract incompatibly requires a new major API
version.

The `/api/**` aliases remain supported for at least one complete minor application release
after the bundled React client has shipped exclusively on `/api/v1/**`. Removal also
requires all of the following:

1. a repository-wide audit finds no production or test client still generating legacy URLs;
2. release notes announce the removal and provide the mechanical prefix migration;
3. alias-equivalence tests are deliberately replaced by a documented major-version decision;
4. no alias is removed in a patch release.

There is no speculative v2 contract in this repository.

## OpenAPI

The REST API is documented via **SpringDoc OpenAPI / Swagger UI**. When the application
is running, use:

| Resource | URL | Purpose |
|---|---|---|
| Swagger UI | [http://localhost:8080/swagger-ui.html](http://localhost:8080/swagger-ui.html) | Interactive group selector |
| Canonical v1 JSON | `/v3/api-docs/rest-v1` | Supported current route set |
| Legacy compatibility JSON | `/v3/api-docs/legacy-compat` | Deprecated aliases during migration |
| Combined JSON | `/v3/api-docs` | Framework-generated aggregate view |

Executable contract tests maintain an explicit inventory of every REST controller and
require identical canonical and compatibility mappings. Adding a controller without a
versioning decision therefore fails normal repository verification.

## Errors, downloads and streams

The global RFC 9457-style `ProblemDetail` payload produced by the application is part of
the v1 contract. Its stable machine fields, HTTP status and sanitization rules may only
change compatibly within v1. Internal exception text, credentials, camera URLs, filesystem
paths and provider payloads are not public contract fields.

Image, ZIP and CSV/JSON export endpoints use the same `/api/v1/**`
version boundary as JSON endpoints. Their status codes, media types, content-disposition
semantics and error responses are therefore versioned with REST. The compatibility alias
serves the identical bytes from the same handler during the migration window.

The experimental `POST /api/v1/hdr-timelapse/{sessionId}/video` route returns HTTP `501` with code `HDR_VIDEO_UNAVAILABLE` for an existing session when the configured encoder is the test adapter.

## Endpoints (port 8080)

The tables below list canonical paths. Replacing `/api/v1` with `/api` addresses the
temporary compatibility alias.

### Camera Profiles

| Method | Path | Description |
|---|---|---|
| `GET` | `/api/v1/cameras` | List all camera profiles |
| `POST` | `/api/v1/cameras` | Create a new camera profile |
| `GET` | `/api/v1/cameras/{id}` | Get a camera profile by ID |
| `PUT` | `/api/v1/cameras/{id}` | Update a camera profile |
| `DELETE` | `/api/v1/cameras/{id}` | Delete a camera profile |
| `GET` | `/api/v1/cameras/{id}/status` | Get camera connection status |
| `GET` | `/api/v1/cameras/{id}/liveview` | Get a Live View frame |
| `POST` | `/api/v1/cameras/{id}/capture` | Trigger a capture |
| `POST` | `/api/v1/cameras/{id}/focus` | Adjust focus position |
| `GET` | `/api/v1/cameras/search?q=...` | Full-text search camera profiles |

### Stacking Jobs

| Method | Path | Description |
|---|---|---|
| `GET` | `/api/v1/jobs` | List all stacking jobs |
| `POST` | `/api/v1/jobs` | Create a new stacking job |
| `GET` | `/api/v1/jobs/{id}` | Get a stacking job by ID |
| `POST` | `/api/v1/jobs/{id}/start` | Start a stacking job (async capture) |
| `POST` | `/api/v1/jobs/{id}/pause` | Pause a running job |
| `POST` | `/api/v1/jobs/{id}/cancel` | Cancel a job |
| `GET` | `/api/v1/jobs/search?q=...` | Full-text search jobs |
| `POST` | `/api/v1/jobs/reindex` | Trigger Hibernate Search reindex |
| `GET` | `/api/v1/jobs/{id}/export` | Download all frames as ZIP |
| `GET` | `/api/v1/jobs/{id}/frames/{frameId}/image` | Download one frame image |

### Astro Sessions

| Method | Path | Description |
|---|---|---|
| `POST` | `/api/v1/astro/sessions` | Create and asynchronously start an astro capture/stacking session |
| `GET` | `/api/v1/astro/sessions` | List astro sessions and persisted stacking provenance |
| `GET` | `/api/v1/astro/sessions/{id}` | Get current status, stacking mode and bounded stacking progress |
| `POST` | `/api/v1/astro/sessions/{id}/abort` | Cooperatively abort capture, focus scan or stacking |
| `DELETE` | `/api/v1/astro/sessions/{id}` | Delete one terminal session and its output files |
| `GET` | `/api/v1/astro/sessions/{id}/result` | Get a completed session record with result path and summary |

`captureConfig.stackingConfig` is optional. A create request that omits it preserves the
historical Mean behavior:

```json
{
  "captureConfig": {
    "frameCount": 8,
    "exposureTimeMs": 5000,
    "iso": 1600,
    "delayBetweenFramesMs": 1000,
    "imageFormat": "PNG",
    "saveRaw": false,
    "saveJpeg": true,
    "captureDarkFrame": false
  },
  "focusConfig": {
    "strategy": "MANUAL_FIXED",
    "scanSteps": 5,
    "scanStepSize": 10
  }
}
```

The persisted session response always contains the resolved configuration under
`captureConfig.stackingConfig`; for an omitted request value it is normalized to:

```json
{
  "captureConfig": {
    "stackingConfig": {
      "mode": "MEAN",
      "sigmaThreshold": 2.5,
      "maxIterations": 3,
      "minimumSamples": 4
    }
  }
}
```

Supported modes are `MEAN`, `MEDIAN` and `SIGMA_CLIPPED_MEAN`. Sigma parameters are
persisted even for non-sigma modes so the complete submitted provenance can round-trip
without hidden defaults. The service executes exactly the persisted configuration.

While status is `STACKING`, `stackingProgressPercent` reports cooperative row progress in
the range `0..100`. Active-process polling receives the latest in-memory percentage.
Durable checkpoints are stored in 5-percentage-point increments, with exact progress
written on failure/abort and 100 on successful completion. This avoids a database write
per image row while preserving useful last-known progress after process loss or restart.
Historical database rows and clients that omit the new configuration continue to resolve
to `MEAN`.

### Analysis

| Method | Path | Description |
|---|---|---|
| `POST` | `/api/v1/portrait-capture/calibrations` | Start [calibrated portrait capture](calibrated-portrait.md#authenticated-http-workflow) and transfer each test exposure. |
| `POST` | `/api/v1/portrait-capture/calibrations/{id}/plan` | Measure coverage and test the proposed fusion within the requested limits. |
| `POST` | `/api/v1/portrait-capture/calibrations/{id}/final` | Confirm a reviewed plan and capture fresh originals. |
| `POST` | `/api/v1/portrait-capture/runs/{id}/render` | Render a completed final series into a ZIP containing the reference, RGB16 PNG and TIFF, and a report. |
| `POST` | `/api/v1/analysis/hyperreal-portrait` | [Create a reference-guided portrait](hyperreal-portrait.md) from uploaded frames or one stored job. Optionally [stack focus across the head](portrait-focus-stack.md). Returns two PNGs and a JSON report in a ZIP. |
| `POST` | `/api/v1/analysis/sharpness` | Analyse frame sharpness |
| `POST` | `/api/v1/analysis/movement` | Detect movement between frames |
| `GET` | `/api/v1/analysis/plugins` | List all registered analysis plugins |
| `POST` | `/api/v1/analysis/plugins/{name}/analyze` | Run a named plugin on an uploaded image |
| `POST` | `/api/v1/analysis/merge-stack` | Upload and merge a frame stack |
| `POST` | `/api/v1/analysis/merge-stored-stack/{jobId}` | Develop and merge the original files from a stored capture job |
| `GET` | `/api/v1/analysis/merge-result/{jobId}` | Download a cached merged result |

Both merge endpoints accept 2–100 frames and an optional `fusion` query parameter. The default 50 MB multipart request limit still applies. The embedded server accepts up to 102 parts so the 100 images can be accompanied by `jobId` and `fusion` form fields. Unknown methods return HTTP 400. Exceeding the multipart size or part count limit returns HTTP 413. Use the same parameter with `merge-result`. The cache keeps each method separate. The PNG response identifies the method in `X-Photographer-Stack-Fusion`. Cross-origin deployments must expose this header to the gallery.

| Method | Behaviour |
|---|---|
| `PIXEL` (default) | Select the largest absolute Laplacian per pixel. Stored originals retain colour. The legacy multipart path without area selection returns grayscale. A merge with area selection uses the colour file processor. |
| `REGIONAL` | Weight RGB samples by local contrast at two scales. Return an 8-bit RGB PNG. Multipart requests use temporary files and the same processing budget as stored originals. |
| `ADAPTIVE` | Experimental. Estimate translation and focus breathing relative to the first readable frame. Fall back to local translation when only small areas match. Combine local colour and luminance detail in capture order. Both upload paths return an 8-bit RGB PNG under the same processing budget. |
| `ADAPTIVE_AUTO` | Experimental. Use only a verified whole-frame transform with at least 1.5 pixels of root mean square displacement across pixel centres. No local adjustment. |
| `ADAPTIVE_FIXED` | Experimental. Use adaptive blending at the original pixel positions, skipping alignment. |

For example, send `POST /api/v1/analysis/merge-stored-stack/{jobId}?fusion=REGIONAL` and retrieve the result with `GET /api/v1/analysis/merge-result/{jobId}?fusion=REGIONAL`. This setting applies only to the requested merge. The capture preview and stop advice are unchanged.

For all three Adaptive variants, `X-Photographer-Stack-Adjusted` counts all transformed frames after the reference. `X-Photographer-Stack-Local` counts the subset adjusted only in matching areas. Subtract the second count from the first to get the number of global transforms. A frame with several local adjustments counts once. Both headers survive cache retrieval and are exposed to cross-origin clients. Older servers may omit the local count.

### Select frames by focus area

Optionally add `sml=columns,rows,tile,...` to either merge request and to the corresponding cache lookup. For example, `?fusion=ADAPTIVE_FIXED&sml=8,8,7,24` selects the last cell of row one and the first cell of row four. Indices start at zero and proceed left to right from the top of the developed raster. Grid dimensions range from 1 to 64. Supply 1–32 tile numbers. Cell boundaries use floor division, with at least 8 pixels per side and a maximum cell width of 65536. The cache key includes the normalized grid and tile set. Supply query parameters outside the multipart body.

The first pass scores each unwarped cell with the mean sum of absolute horizontal and vertical second differences of luminance (SML). For a peak H and its preceding minimum L, require H − L ≥ max(0.25, 0.20 L). Accept scores at least H − 0.10 (H − L). A bounded minimum cover selects frames for a second pass in original order. Unreadable originals fail the request to preserve indices. RAW fallback restarts the entire selection with embedded previews. Reading and developing frames twice can cost more than a full merge.

- `X-Photographer-Stack-Selection` reports `REDUCED` or `ALL` for a proven minimum. `UNRESOLVED` and `SEARCH_LIMIT` retain the entire input.
- `X-Photographer-Stack-Indices` lists the original zero-based positions used, separated by commas. A single position is possible. The first retained image sets the canvas.
- Both headers are absent for an ordinary merge. Expose both headers to cross-origin clients. Selection concerns the marked details only and never signals the camera to stop.

A zero total can indicate an already aligned stack or insufficient shared detail. The algorithm assumes a stationary subject. Rotation, parallax and independent subject motion can still cause double edges.

The stored-stack endpoint returns a PNG from the original files on the server. The response headers `X-Photographer-Stack-Source` and `X-Photographer-Stack-Frame-Count` report the development path (`RAW`, `RASTER` or `EMBEDDED_PREVIEW`) and the number of files used. Embedded previews let a CR3 stack remain usable when native development is unavailable or exceeds the configured budget.

RAW analysis and stored-stack processing share the `focusstack.processing.decode.max-workers` and `focusstack.processing.decode.max-bytes` settings. By default they use the JVM's available processors and three quarters of its maximum heap up to 1 GiB. The limits apply to admitted processing work and its estimated working buffers. Regional fusion keeps four floats per pixel (16 bytes) plus rolling rows and reuses the space of a released decode slot for the final RGB output. Pixel selection needs about 8 bytes per pixel. Adaptive fusion reserves 28 bytes per pixel plus 112 bytes per column per parallel band. Its two luminance pyramids and rolling buffers are reused throughout the sweep. The extra memory can reduce parallel decoding or trigger the preview fallback sooner.

## WebSocket and event schema v1

Real-time transport is versioned independently from REST so changing the REST prefix does
not break established browser connections:

| Endpoint | Protocol | v1 contract |
|---|---|---|
| `/ws` | STOMP over SockJS | Stable v1 connection endpoint |
| `/ws/plain` | Plain WebSocket | Stable v1 browser bridge |
| `/topic/jobs/{id}/progress` | Subscribe | v1 job-progress payload |
| `/topic/jobs/{id}/logs` | Subscribe | v1 sanitized log payload |

During browser sign-in the client sends HTTP Basic credentials to
`POST /api/v1/browser/socket-session` at the configured REST base with
`X-Requested-With: XMLHttpRequest`. A successful response returns HTTP 204
and establishes an HttpOnly session cookie. The same-origin `/ws/plain`
handshake recognizes this grant. REST calls still authenticate independently.
A native client can send Basic authentication on its upgrade, including when it
supplies a different Origin. A second host configured through `VITE_WS_URL`
receives no login password. For browser streaming, proxy the socket through the
same origin as the authenticated frontend. To revoke the browser grant and
close its streams, use the same headers on `DELETE /api/v1/browser/socket-session`.

The existing endpoints and topic payloads are schema version 1. Additive optional fields
are compatible. A breaking envelope or field-semantics change requires a new endpoint or
topic namespace such as `/ws/v2` or `/topic/v2/**`; it must not silently replace v1.

---

> **Tip:** For full request/response schemas, use the `rest-v1` Swagger UI group.
> The interactive documentation is generated from the same controller methods that serve
> both canonical and compatibility paths.
