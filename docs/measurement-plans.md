# Spatial focus coverage and astronomical dither planning

The Photographer API can evaluate an existing sequence or the latest prefix of an acquisition. Start the application normally and use an authenticated Photographer account. The examples use HTTP Basic and prompt for the password. The default Spring multipart request and file limits are 50 MB. The analysis endpoints additionally bound the complete upload at 256 MiB.

## Focus coverage

Use a registered stack with equal pixel dimensions, orientation, crop, exposure and processing. Register frames beforehand when there is subject movement, camera movement or focus breathing. With a saved focus stack, upload the photographs in acquisition order as repeated multipart parts.

```bash
curl --fail-with-body -u "$PHOTO_USER" \
  -F 'images=@near.png' -F 'images=@middle.png' -F 'images=@far.png' \
  -F 'blockSize=64' -F 'threshold=0.3' \
  http://localhost:8080/api/v1/analysis/focus-coverage
```

The Java 25 app builds the coverage sets from measured images. The versioned Regelsuche measurement core chooses the covering subset during the HTTP request. The executable app JAR includes the dependency for offline analysis.

Each tile passes if any frame reaches the requested normalized ImageJ Laplacian-variance threshold. Select subject tiles with optional repeated `tiles` fields (zero-based row-major indices). Otherwise the entire grid is required. Calibrate the threshold against separately judged sharp and blurred examples for the subject, noise level and magnification. Flat backgrounds, highlights and amplified noise can be poor focus indicators.

For a registered line target, crop tightly around the detail and add `-F lineOrientation=VERTICAL` or `HORIZONTAL`. The direction names the lines. A passing tile also needs more than twice as much variation across the lines as along them and more total variation than one full black-to-white step per scanline. This rejects a perpendicular grating and a plain edge. Noise or a different parallel pattern can still pass. The default `ANY` retains the ordinary tile rule. This analysis does not issue camera commands.

`coveredTilesPerPrefix` counts distinct passing ROI tiles after each input frame. `firstCoveredPrefixLength` is the earliest count of exposures at which coverage is complete. A null result lists the `unresolvedTiles`. Use the result as a stop advisory in a capture client. `selectedFrames` names a sufficient subset of the **entire supplied stack**, using zero-based indices. `greedyFrames` provides the simple largest-new-coverage baseline. `MINIMUM` certifies least cardinality under this tile rule. `SEARCH_LIMIT` returns a sufficient incumbent when the exact search budget expires. `UNCOVERED` means the supplied frames cannot cover the ROI at this threshold. Limits are 48 frames, 16,384 tiles, tile sides of 16–1,024 pixels and 1–100,000 search nodes (`maxSearchNodes`, default 10,000). This advisory does not actuate the camera.

### Check whether a stop preserves the subject

A tile can pass on background texture while the required lettering is still blurred. In the [optical pilot](focus-pilot.md), a reproducible example reaches coverage after frame 1 but only resolves the required lines in frame 3. Use the [local benchmark](focus-benchmark.md) for longer RAW sequences, including the 999-frame macro dataset. Treat the prefix as advice. Continue capturing complete sequences during validation.

```bash
mvn -B -pl app -am -Pfocus-pilot -DskipTests test
```

This runs a local synthetic replay, including the actual multipart controller, independent line checks and four fusion workflows. The [pilot guide](focus-pilot.md) covers private Canon sequences, calibration, blinded review, Fiji and the limits of the timing results.

## Registered dither planning

Photographer builds the observation graph from registered frames, masks and candidate offsets. For connected sky cells, the shared Java 25 Regelsuche core computes the exact worst-case contrast variance as an effective resistance.

Use **unwarped** detector exposures in capture order. For a completed Photographer astro session these are the ordered PNGs in its `frames` directory. The service accepts supported image files including processed CR3 RAW. The measurement endpoints require a decodable RAW plane for CR3, to keep coordinates consistent. The star detector uses a centered window of up to 2,048 × 2,048 decoded pixels for registration. The modeled detector patch can use any common crop inside the image. Specify hot-pixel and per-exposure exclusions relative to that patch.

```bash
cat > patch.json <<'JSON'
{
  "width": 4, "height": 4, "pixelsPerCell": 2, "toleranceInCells": 0.15,
  "badSensorCells": [5], "exclusionsByFrame": {"1": [11]},
  "candidateExposures": [{"dx": 0, "dy": 1}, {"dx": 1, "dy": 1}],
  "testLossOfOne": true
}
JSON
curl --fail-with-body -u "$PHOTO_USER" \
  -F 'images=@frame_0000.png' -F 'images=@frame_0001.png' \
  -F 'patch=@patch.json;type=application/json' \
  http://localhost:8080/api/v1/astro/dither-plan/frames
```

The star matcher estimates translations to the selected reference in the original decoded coordinates. At least three matched stars are required. The response maps accepted and rejected exposures to the original upload order. `pixelsPerCell` is the pitch of one modeled monochrome sample in those coordinates. For example use two for one Bayer phase on an unscaled, correctly oriented sensor grid. A pitch measured in RAW pixels requires registrations in those same coordinates. Rotations, rescaled previews, subpixel interpolation, different Bayer phases and departures beyond the supplied tolerance require a different model or calibrated external offsets. The returned `problem` can be saved and replayed directly at the JSON endpoint. Extra candidate shifts are always absolute sensor-to-reference displacements in cells.

```bash
curl --fail-with-body -u "$PHOTO_USER" -H 'Content-Type: application/json' \
  -d '{"width":4,"height":4,"boundary":"PERIODIC","testLossOfOne":true,
       "exposures":[{"dx":0,"dy":0},{"dx":1,"dy":0},{"dx":0,"dy":1},{"dx":1,"dy":1}]}' \
  http://localhost:8080/api/v1/astro/dither-plan
```

The additive model assigns an unknown sky signal and an unknown stable detector offset to each sampled cell. A valid observation links its detector cell to a translated sky cell. Only within-component sky differences are identifiable. `missingSkyCells` counts unobserved cells, `observedSkyGauges` counts independent zero points and `unresolvedSkyPairs` counts unidentifiable sky contrasts. For independent equal-variance observation errors the worst identifiable contrast over a fully connected sky equals the largest effective resistance between sky nodes times the single-observation variance. The API returns its multiplier as an exact rational. In the periodic 4 × 4 example it is 3/4 with all four exposures and 9/8 after any one is lost. Real stacks always use cropped edges. Additional exposures rank by unresolved pairs, then missing cells, then exact variance when available. Equal scores preserve all tied candidate indices.

Connectivity uses a sparse union-find on at most 262,144 patch cells, with up to 256 exposures including candidates and a total scan-work limit of 32 million cells across requested scenarios. Exact rational variances are available for patches of up to 24 cells within a separate total cubic solve budget. `EXACT_SOLVE_LIMIT` identifies a connected design analyzed for identifiability only. `UNIDENTIFIABLE` identifies missing sky data or disconnected gauges. Predictions concern additive offsets with uniform observation variance. Multiplicative gain, target variation, sky gradients, atmospheric changes and correlated noise need additional calibration.

## Regression cases

```bash
mvn -B test -pl app -am \
  -Dtest=FocusPilotTest,FocusStackCoverageTest,DitherCalibrationPlannerTest,MeasurementPlanControllerTest \
  -Dsurefire.failIfNoSpecifiedTests=false -Djava.awt.headless=true
```

The focus tests compare identical mean sharpness with different spatial coverage, check a greedy counterexample and cross-check 80 small instances with independent subset enumeration. The dither tests cover a rational periodic benchmark, cropped and masked boundaries, missing exposures, large-patch limits and translations recovered from synthetic star images. Multipart tests decode real PNG streams through the public endpoints. These controlled fixtures evaluate the implementation. Sensitivity to noise, texture and optical conditions requires held-out acquisitions.

## Reproducing a measurement plan

Photographer uses [Regelsuche (RRID:SCR_029478)](https://scicrunch.org/resolver/SCR_029478) for minimum-cover focus selection, calibrated portrait capture planning and effective-resistance analysis of registered astronomical frames. See [calibrated portrait](calibrated-portrait.md) and [focus benchmark](focus-benchmark.md). Cite the exact SDK artifact used. The resource RRID and [concept DOI](https://doi.org/10.5281/zenodo.20951899) do not identify a particular SDK build.
