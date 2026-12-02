# Local camera independence implementation plan

> Execution: use subagent-driven development with isolated worktrees, focused tests and independent review. The user explicitly requested both this plan and its implementation; no additional design approval is required.

**Goal:** Complete the missing local workflows that reduce reliance on Canon accounts, desktop software and restricted application workflows.

**Architecture:** Extend the existing framework-light camera contracts, physical-camera lease manager, CR3 modules and authenticated Spring/React application. Durable import state is filesystem-backed; previews share one bounded physical-camera producer; optional exposure support is explicit. Keep display overlays and developed exports separate from camera originals.

**Tech stack:** Java 25 application / Java 21 standalone CR3 libraries, Spring Boot, React/Vite, JUnit/AssertJ, Vitest, Maven reactor.

**Specification:** [Local camera independence design](../specs/2026-12-01-local-camera-independence-design.md).

## Global constraints and review focus

Follow `.github/copilot-instructions.md`, camera ownership and exact advertised CCAPI methods. New API routes require local authentication. Avoid host-path authority in browser requests and source secrets in responses. Keep memory and work bounded. No fake exposure settings, no JPEG-as-RAW, no encoded payload mislabeled CR3, no claim of physical hardware verification from synthetic tests. Preserve first-frame APIs and clean-room provenance.

Independent tasks use isolated worktrees from the plan commit. Each implementation commits only its assigned scope; root integrates shared routes and resolves any overlapping transport composition. Test first at the behavior boundary, implement, run the smallest owning Maven reactor and report exact commands. The final integrated tree is tested once through the full product gate. No unrelated dependency upgrades.

## Task 1: Durable original import and verified backup

**Owner/scope:** `common-api` optional original media contracts as needed; `camera-ptp` bounded media operations; new `app/.../camera/imports/` services/controllers; focused changes to production media adapters; new frontend `OriginalImport.jsx`, import API and tests. Do not edit shared `App.jsx`, `BrowserRoutes.java`, navigation or application-wide CSS; report integration hooks.

1. Write failing tests for byte-identical CR3 ingestion, interrupted/replaced source, duplicate content, independent backup failure and authorization before device access.
2. Use the production `CameraMediaProvider` and direct-control lease, not stub generic adapters. Browse with server-issued item identities and bounded pages. Add a bounded USB original source only for supported operations, retaining storage/handle identity.
3. Persist accepted jobs before execution. Implement checked chunk transfer to private partial files, durable restart state, verified immutable publication and SHA-256 deduplication. Revalidate reused source bytes or restart. Keep finite concurrency/retries and safe cancellation.
4. Add optional deployment-configured backup root with staging, independent verification/status/retry and no user-selected paths. Missing/offline backup must leave primary downloads usable.
5. Add authenticated list/start/status/retry/cancel/original/preview routes with owner checks and sanitized errors. Original streams from disk and is unchanged.
6. Add browse/select/progress/history/retry/download UI, preview/original distinction, and stale-poll cleanup. Surface unsupported media operations honestly.
7. Run focused service/transport/security/UI tests; document configuration and restart semantics in a new feature page. Commit and report integration hooks, limits and test results.

## Task 2: Validated CR3 sample and sensor selection

**Owner/scope:** `canon-cr3-container`, `canon-cr3-core`, minimal metadata changes, clean-room source/experiment records and tests. Continues into Task 3 in the same isolated branch.

1. Predeclare sample-table and explicit-secondary selection hypotheses with fixed fixtures in the clean-room record. Use standards and original fixture observations; external decoders are black-box references only.
2. Add failing synthetic tests for variable/fixed `stsz`, `stsc` runs, interleaved chunks, `stco`/`co64`, nonzero stream origin, missing/ambiguous mappings, out-of-media extents and overflow. Preserve existing `Cr3Track` constructors/accessors.
3. Parse bounded sample tables and optional timing, expose frame/sample descriptors. Respect actual track ordinal when matching CCDT.
4. Add immutable selected-frame/track decoding and exact streaming encoded-sample export. Selection must apply consistently to native pixels, regions and development; unknown per-frame metadata must be explicit.
5. Recognize secondary data only from validated structural/CCDT evidence. Verify real EOS R DPRAW outputs against registered black-box native sample references if available; record lack of real burst qualification separately.
6. Run focused container/core tests and all existing sample regressions. Commit an independently reviewable change before adapter work.

## Task 3: RAW frame workflows in ImageIO, CLI, ImageJ and gallery

**Owner/scope:** `canon-cr3-imageio`, `canon-cr3-cli`, `cr3-imagej`, new job-scoped RAW REST service/controller and new frontend `RawFrameBrowser` component/API; related tests and docs. Do not edit shared React router or `StackGallery.jsx`; report its integration props.

1. Write tests demonstrating `getNumImages`, indexed read/raster/metadata/region behavior and independent primary/secondary selection. Frame zero and JPEG-only input remain compatible.
2. Implement frame/track listing and bounded selected/range export in CLI. Use existing valid DNG metadata/export where applicable, native 16-bit TIFF for sensor data and exact `.crx` payload for encoded extraction. Do not label a payload a CR3 container.
3. Add a discoverable ImageJ burst/sequence workflow with frame selection and correct channel/time axes; use lazy or explicitly bounded loading for large rolls. Keep secondary sensor data explicitly identified.
4. Expose authenticated job-member-only raw frame/track descriptors, indexed previews and selected export using `FrameDataStore.getOriginalFrame` and `RawDecodeBudget`, preserving source originals.
5. Add a bounded filmstrip, frame/range/track selection, clear output-format labels, decode failures and stale URL cleanup. Test source membership and selection changes.
6. Run reactor tests for ImageIO/CLI/ImageJ plus focused app and frontend tests. Document supported sample tables, unknown metadata and physical fixture coverage. Commit and report hooks.

## Task 4: Guided shared preview and clean OBS source

**Owner/scope:** new preview service/controller, OBS scoped security/routes, shutdown integration, dedicated frontend camera-preview/OBS pages, hooks/helpers/styles/tests; focused existing camera snapshot correction if needed. Do not edit shared `App.jsx`, `BrowserRoutes.java`, navigation or `CameraList.jsx`; report exact route hooks. Scope new CSS to feature classes.

1. Write ownership/lifecycle tests: concurrent viewers and physical aliases share one producer; one latest frame; bounded workers; expiry, errors and shutdown stop transport before lease release.
2. Implement authenticated bounded frame polling and demand expiry using existing lease identities. Validate MIME/size and derive image dimensions from decoded pixels. Preserve legacy JSON endpoint contract.
3. Build guided preview with fit-to-image overlays: crop/aspect, grid, portrait guides, safe area and reference-image opacity; save named display presets locally. Source originals remain unchanged.
4. Add clean OBS page supporting up to four explicit camera profile IDs, scoped same-origin form sign-in with CSRF and an independent session context. Source URLs contain no credentials. Stop requesting on authentication failure. Test scoped login cannot authenticate unrelated APIs.
5. Measure distinct presented frame cadence and actual resolution; no fixed FPS or camera-mode claim. Display waiting/busy/unsupported/disconnected states. Cover abort/blob cleanup and responsive geometry in frontend tests.
6. Integrate graceful application shutdown and document OBS Interact login, source deactivation, physical USB alias limits and local use. Run focused Maven/security/frontend tests; commit and report routes.

## Task 5: Real exposure brackets and bounded capture recipes

**Owner/scope:** root integration branch; new optional exposure interface, `capture-core`, `session-core`, CCAPI exposure implementation, narrow USB exposure changes if independently evidenced, recipe app service/controller and frontend page.

1. Write failing tests that demand actual set/acknowledge/capture/restore ordering, supported-value validation, failure/cancellation restoration and rejection before capture when exposure control is unavailable.
2. Define an optional exposure-compensation capability with current and supported values. Use exact advertised CCAPI GET/PUT endpoint and values; USB implementation requires advertised writable property evidence. Mock provides a realistic tested capability.
3. Fix existing `BracketCaptureService` and its HDR integration so nonzero EV requests cannot succeed as metadata only. Restore original settings in terminal paths. Keep existing HDR processing limitations explicit.
4. Add bounded recipes with EV steps, focus moves, repeats and interval, asynchronous progress/cancel and saved recipe definitions. Hold one camera lease through execution, use processing/original capture where supported, and preserve captured originals through existing frame storage.
5. Add a recipe editor/preview/run UI and show optional capability availability. Reuse existing focus-stack, astro and bird-trigger navigation.
6. Run focused capture/session/app/frontend tests and document actual time semantics, limits and capabilities. Commit.

## Task 6: Integration, diagnostics and portable local running

**Owner/scope:** root integration branch; shared React routes/navigation/camera cards/gallery, `BrowserRoutes`, runtime diagnostics and local profile/launchers, canonical documentation links.

1. Cherry-pick reviewed task commits, resolve shared backend composition deliberately, and wire camera workspace, original import, raw filmstrip, recipes and clean OBS paths.
2. Display existing sanitized capability diagnostics and explicit optional-provider support. Separate software support, advertised operations and hardware verification; list physical USB aliases correctly.
3. Add a durable local profile and Linux/macOS shell plus Windows PowerShell launchers for the shipped Java 25 JAR, with loopback binding and safe credential input. Do not change test/default database assumptions or Docker PostgreSQL settings.
4. Update quickstart, camera setup and feature navigation. Map every original recommendation to existing or new implementation and list concrete verification limits.
5. Exercise mock-camera paths in a packaged application, including local sign-in, preview and OBS separation, import/history, recipes and gallery. Verify desktop and narrow layouts and no console errors attributable to changes.

## Task 7: Independent review and final verification

1. Review each isolated task for specification compliance and code quality; inspect actual diffs and tests. Fix material findings before integration is accepted.
2. Run the integrated canonical `bash scripts/verify-product.sh`, plus Maven frontend checks, lint/build and packaged browser checks. Keep exact logs and do not equate a skipped integration suite with a passing product gate.
3. Run fixed CR3 native reference comparisons and record source, input/output hashes and metrics; never infer camera burst qualification from a synthetic rewrapped file.
4. Perform whole-branch review of ownership, access control, corruption/recovery cases, resource bounds and compatibility. Address remaining findings with focused regression tests.
5. Commit the complete implementation, publish manageable reviewable PRs where repository access permits, and report delivered functions, exact verification outcomes and remaining real-device qualification.
