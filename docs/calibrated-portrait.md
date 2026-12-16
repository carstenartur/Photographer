# Calibrated portrait capture

Open **Portrait → Use camera · Focus + HDR**. First measure a sweep on the actual subject and setup. Then photograph a fresh, shorter sequence for the chosen expression. The subject can relax while the server measures the test files and tries combinations. Only the final sequence supplies pixels to the finished portrait.

## At the camera

1. Frame one nearly frontal face, including hair, ears and neck. Use a tripod, steady light, fixed white balance, single shooting and a reproducible starting focus. Disable camera bracketing and autofocus on release. Close other camera applications, live previews and OBS sources. Prefer aperture priority to keep depth of field stable. Choose a shutter speed fast enough for a person throughout the bracket.
2. Choose **Check camera**. Set a starting focus near the nose and move towards the ears, or reverse the direction. Pick 2–8 positions, a relative step of 1–3 and a settling delay of 0–2,000 ms. Choose 2–4 distinct compensation offsets including zero. For instance, four positions at 0, −1 and +1 EV give 12 tests. Use only supported values. The maximum is 24 test shots.
3. Choose **Capture … test photos**. Each original transfers before advancing. Keep the head in approximately the same position throughout the tests. The lens stays at its last setting. The service attempts to restore the initial exposure compensation even on cancellation.
4. Set the maximum number of final photos and the time between the first and last shutter commands. Choose **Calculate plan**. Each row shows which regions the shot can cover. If the plan is blocked, inspect the reported gaps. Widen the sweep for a soft nose or neck, reduce the step for missed intermediate detail, add a brighter exposure for dark hair or a darker one for clipped skin. More light can help with both noise and motion. Repeat the tests after changing the setup.
5. Return the lens to the **first test position**, even if the first selected exposure is later in the sweep. Restore framing, pose and lighting. Use **Check preview** if available. Confirm the starting conditions and choose **Capture final series**. Hold the expression through the final exposures. A completed run can be reopened by ID.
6. Choose **Render final portrait**. Inspect the reference and result at actual size, especially eyelashes, hair against the background, lips and neck. The ZIP contains `reference.png`, RGB16 `portrait.png` and `portrait.tiff`, and `report.json`. Inspect `unresolvedAreas` before accepting the result. A new blink or head movement can still spoil an otherwise successful plan.

## Camera requirements and limits

The production implementation uses Canon CCAPI. It needs relative focus control, exact readable and writable exposure compensation in P, Av or Tv, a single shutter POST, card listing and added-media polling. USB compensation is currently unavailable. Use a card with a small, unambiguous listing. The complete listing must fit within 100 pages and 1,000 media items, including room for RAW/JPEG pairs. No physical camera or firmware has been qualified by the automated tests.

Each run holds an exclusive camera lease. When live view is available the service checks a single detected face before each run and compares position, eye spacing, tilt, nose displacement and brightness. An unusable preview blocks capture. A camera without live view relies on the operator's check. Lens steps are relative. The service cannot read an absolute starting distance or reliably detect a changed lens, aperture, pose or light. Repeat calibration after such changes. A different camera identity, transfer mode or starting compensation invalidates the plan.

CCAPI sends one shutter command with autofocus disabled per selected frame. It waits for a distinct added-media event before changing settings. It never retries an uncertain shutter command. The final run downloads originals together after the last trigger, preferring a complete CR3 sequence and grouping RAW/JPEG companions. Missing, extra or ambiguous files fail the run. No card files are deleted. Other providers may transfer synchronously, which is shown in the plan. Stored files and the journal follow [capture recipe storage and recovery](capture-recipes.md).

## How a short sequence is chosen

The server measures the nose, both eyes, mouth, both ears, hair, chin and neck. The markers are estimates. Check that they actually fall on the intended features. Skin without texture, a high collar, cropped hair or a dark background can make a region inconclusive.

A frame can supply evidence for a region only if its noise-adjusted detail score is at least 3 and at least 85% of the best observed there. A shadow sample allows at most 5% of pixels with the strongest channel below 20 on a 0–255 scale. A highlight sample allows at most 2% at or above 250. These tests use values before exposure correction. A sharp, well-exposed patch may satisfy both tests. A brighter but blurred patch cannot fill a sharpness gap.

The solver uses Regelsuche minimum cover to bound an ordered search among measured shots. It requires all 18 checks, at least two focus positions and two exposures. It minimizes shot count first, then estimated time within the limits. It retains the tested direction and repeats lens movements through omitted positions. The estimate includes measured lens travel, settling, EV changes and shutter waits. It excludes setup before the first command and transfer after the last. Synchronous captures include their in-between transfers.

The server tries the actual alignment and fusion on up to four candidate subsets, in preference order. A failure at a feature can therefore change the selection. If none pass, the final action stays disabled. The search covers only the supplied grid and order. The cap on trial fusions can leave other workable combinations unexplored.

The measured window is between command starts. It does not measure sensor exposure times. When the time limit is reached, the service stops issuing further shots. It cannot interrupt an in-flight call or guarantee how long the camera will be busy. A timeout or cooperative cancellation can leave a partial series. Only complete final runs can be rendered.

## Image processing

The [portrait registration](portrait-focus-stack.md) uses local YuNet landmarks, similarity alignment and local matching. The sharpest reliable pair of eyes guides reference selection. Inconsistent motion suppresses contributions. Only matching detail inside a feathered head and neck mask is combined. The same tone curve applies to the whole reference to avoid a brightness step at the mask edge.

The processor approximates linear light by inverting the sRGB transfer, compensates for relative EV, lifts dark tones while preserving black, and compresses highlights. It weights local detail and exposure reliability. The result is a display-ready RGB16 photograph. EV offsets and developed samples cannot determine absolute scene radiance. An 8-bit source keeps its original information limit. A brightened pixel count measures tone changes. It cannot prove recovery of texture or distinguish it from noise. Fully clipped or black detail across all exposures remains lost.

The processor reads originals in passes. It reserves 80 MiB plus the largest input size and 38 bytes per pixel from the shared decode budget before measuring or fusing. This is a scheduling estimate. Large originals can exceed the configured budget. A change in dimensions or RAW/raster source type is rejected when rendering.

## Authenticated HTTP workflow

All paths in this table use `/api/v1/portrait-capture`. Use the same signed-in user for the entire workflow.

| POST path | Request and result |
|---|---|
| `/calibrations` | `{"cameraId":"cam","positions":4,"focusStep":1,"offsets":[0,-1,1],"settleMillis":80}` starts a calibration and returns a run with HTTP 202. |
| `/calibrations/{id}/plan` | `{"maxMillis":3000,"maxFrames":12}` measures a completed calibration. Check `ready`, `reason`, `missing`, `shots` and `estimatedMillis`. Limits allow 100–60,000 ms and 2–24 photos. |
| `/calibrations/{id}/final` | Send the same limits, `"confirmed":true` and `"indices"` containing the exact zero-based `shots[].index` values in order. Returns a new run with HTTP 202. |
| `/runs/{id}/render` | Submit the completed **final** ID to receive the ZIP. |

Poll `GET /api/v1/capture-recipes/runs/{id}` and cancel with `POST /api/v1/capture-recipes/runs/{id}/cancel`. Inspect `portraitPhase`, `calibrationId`, `windowMillis` and each frame's `timing`. The recipe view shows one row per shot. Use `driveCommands` for the number of lens movements. The reviewed plans and numerical observations each have a 100-entry cache expiring after two hours of inactivity. Recalculate after eviction or a restart. No RAW decoding is required to arm a reviewed plan.

## Repeat the public replay

The optional tests reuse [public focus scenes](focus-public-scenes.md) and [Stanford People 7](portrait-focus-stack.md#repeat-locally). Run with Java 25 from the repository root. The tests themselves never fetch photos.

```bash
set -eu
DATA=$(mktemp -d)
curl -fsSL https://lightfields.stanford.edu/images/people/raw/people_7_eslf.png -o "$DATA/st7"
grep '  st7$' examples/portrait-focus/SHA256SUMS | (cd "$DATA" && sha256sum -c -)
java -Xmx520m examples/portrait-focus/RefocusPeople.java "$DATA"
python3 scripts/fetch_focus_scenes.py "$DATA"
mvn -B -pl app -am test -Dsurefire.failIfNoSpecifiedTests=false \
  -Dtest='PortraitPlanReplayTest,PortraitBurstReplayTest,PortraitPlannerTest,PortraitCaptureControllerTest,PortraitExposureTest,PortraitBurstProcessorTest,CanonCcapiDeferredSequenceTest' \
  -Dportrait.burst.data="$DATA" -Djava.awt.headless=true
```

`PortraitPlanReplayTest` takes eight focus positions and derives 0 and −1 EV variants from the same pixels at each position. It assumes 50 ms lens movement, 30 ms settling, 20 ms exposure adjustment and 100 ms shutter handling. These are simulation inputs. The replay cannot measure real camera speed, dynamic range gain, or movement between exposures.

| Input | Result from 16 candidates |
|---|---|
| `scene6`, static figure | Trial 1 missed the mouth and trial 2 the left ear. Trial 3 selected position 6 at −1 EV and position 7 at 0 EV. All nine regions passed. The tone curve lifted 426 of 426 counted dark pixels. |
| `scene7` | Blocked for missing right-eye detail, mouth shadows and chin highlights. |
| `st14`, Stanford People 7 | Blocked for insufficient neck detail, even though the other eight regions were covered. |

Inspect `app/target/portrait-plan` for the plan, rejected trials and reduced output. `PortraitBurstReplayTest` separately exercises fusion on usable frames from a wider synthetic bracket. No replay establishes a universal two-shot recipe for people. The camera controller tests use a simulated device to verify that six calibration frames can lead to four fresh exposures, with two lens moves across the skipped position and a single final transfer.
