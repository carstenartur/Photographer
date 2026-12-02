# Local camera independence

Date: 2026-12-01. Requested by the project owner: plan all previously recommended functions that are not already present, then implement them. This specification authorizes implementation; it does not assert unmeasured camera compatibility.

## Goal

Make the existing local Photographer application useful without Canon cloud accounts or proprietary desktop workflows: retain camera originals, inspect supported CR3 frame/sensor data, compose guided previews and a clean OBS view, and execute real programmable camera operations.

## Existing foundations

The application already provides authenticated local camera profiles, CCAPI and USB/PTP control, camera session leases, live view, capture, focus stacks, astro sessions, local bird-trigger capture, CR3/C-RAW decoding, DNG/ImageIO export, ImageJ integration, a release JAR and a container image. These remain the foundation. Existing generic import adapters are stubs; the production CCAPI media provider is real. The current HDR bracket records EV offsets without setting exposure. The current CR3 reader addresses the first sample in a track. Default H2 state is volatile.

## Product decisions

### Original import and backup

Provide authenticated card browsing, server-issued selection identities, an asynchronous durable import queue, byte progress, interruption recovery, verified content-addressed originals, duplicate detection and optional independently verified secondary storage. Preserve CR3/C-RAW containers byte for byte even when preview or decoding is unavailable. Expose original download separately from preview/developed output. No camera deletion is part of this feature.

Storage roots are deployment settings, never browser-supplied host paths. A backup failure must not invalidate a good primary copy. A resumed transfer must validate identity and any reused prefix; otherwise restart safely. Chunk response bounds, total length, file signature and local SHA-256 are checked. A local checksum is not a camera-provided checksum. USB support must use advertised bounded operations or an honestly reported safe fallback.

### CR3 frames and secondary sensor data

Parse ISO BMFF sample tables rather than assuming a single sample. Retain frame-zero source compatibility. Select primary frame and explicitly identified secondary sensor track independently. Validate counts, chunk/sample extents, overflow and actual media boundaries. Do not infer secondary data from an arbitrary flag or merge secondary samples into the primary frame count.

Expose frame/track descriptors, indexed decoding, bounded encoded-sample extraction, ImageIO image indices, CLI listing/range exports and ImageJ temporal sequences. The web gallery gains a bounded filmstrip and selected frame export. Existing calibrated DNG support may be reused when the selected frame has the required metadata. Encoded CRX payloads must have a payload extension and description; they are not standalone CR3 files. Preserve the source original for metadata and unsupported cases. No refocusing, depth or DPP-equivalence claim follows merely from accessing a second sensor plane.

### Guided preview and OBS

Add a dedicated camera preview with aspect/crop mask, grid, portrait guides, safe area, local reference-image overlay and saved display presets. Overlay geometry follows decoded image bounds and does not modify captured files.

One bounded producer owns each physical camera preview and shares its latest frame with authorized viewers. Retain only the latest frame, expire demand, and stop the transport before releasing ownership. OBS gets a clean same-origin browser page, scoped local sign-in, stable profile-ID URLs and optional multiple sources subject to actual physical camera identities. No credentials in URLs. Resolution and delivery cadence are measured from decoded/presented frames. Do not advertise target polling rates as camera FPS.

### Capture recipes and genuine brackets

Make EV brackets apply and validate actual camera-supported exposure settings, and restore the prior setting on success, cancellation and failure. Unsupported settings must fail before capture instead of silently recording metadata. Use a dedicated optional capability rather than legacy no-op setters. Offer bounded recipes combining repeat count, interval, EV steps and focus movement, with progress and cooperative cancellation under a single camera lease. Reuse existing focus-stack, astro and bird-trigger features rather than duplicating their engines. Derived HDR fusion/video remains explicitly distinguished from capture sequencing.

### Diagnostics and local running

Show model/firmware/transport and available, unsupported, unavailable or unverified operations based on existing capability diagnostics and optional providers. Add portable shell/PowerShell launchers for the executable JAR and a file-backed local profile, loopback by default. Document USB host requirements and separate tested software behavior from real camera/OS qualification. The application still uses a local backend computer; it is not a standalone mobile camera app.

## Constraints

- Existing local authentication, same-origin validation, physical camera ownership and cancellation boundaries remain effective.
- No firmware modification, Canon licence-check bypass, private manual redistribution, cloud dependency or destructive camera operation.
- No decoder implementation derived from third-party source. Container and sensor selection changes use registered standards and observed fixtures, with clean-room evidence and contributor disclosure.
- Preserve public constructor and frame-zero behavior where practical. New secondary views are explicit.
- Bounded queues, allocations, frame caches, downloads and decode concurrency. File-backed journals recover independently of camera availability.
- Multiple USB profiles currently name the first physical Canon device; aliases must not be advertised as independent cameras.
- Every recommended area receives working code, a reuse decision or a specific evidence-backed limitation. Unavailable hardware qualification is not equivalent to unsupported software and must be labelled separately.

## Acceptance

Automated tests cover exact original bytes, corrupt/truncated/replaced sources, safe recovery, deduplication, backup failure, original access control, multi-sample and secondary-track indexing, selected decoded pixels, ImageIO/ImageJ dimensions and CLI formats, preview ownership/expiry/authentication/geometry, and real bracket set/capture/restore ordering. Frontend behavior is tested through user-visible controls. Run the repository-owned Maven product gate, frontend tests/lint/build and packaged UI checks. Record actual results and environmental blockers without changing dependency versions or skipping required tests to claim success. Hardware acceptance records identify model, firmware and transport.
