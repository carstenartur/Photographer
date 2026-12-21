# RAW measurements, preview calibration and capture planning

Build with JDK 25 from the repository root.

```bash
mvn -B -pl canon-cr3-cli -am package
cli=canon-cr3-cli/target/cr3-cli.jar
```

All commands below operate on local files and create a new output file. Use UTF-8 TSV files without headers. Separate columns with a literal tab. Paths are relative to the table. Blank lines and lines beginning with `#` are ignored. Keep the same physical camera, lens, focal length, framing, aperture, ISO and RAW format throughout a calibration. Repeat for each ISO. Disable automatic lighting changes and use constant, flicker-free illumination. Model and EXIF comparisons cannot detect two bodies of the same model.

## A. Inspect paired noise

```bash
java -jar "$cli" noise-pair dark-a.cr3 dark-b.cr3 pair.json
```

Take two independent exposures without moving the setup. The central half of the width and height is evaluated in sensor coordinates. Arrays use R, Gr, Gb, B order. Signal is the mean after local black subtraction. Temporal variance is the sample variance of frame differences divided by two. Drift measures mean A minus B and spatialSigma describes variation in the pair average. Units are native digital codes or squared codes. A textured scene, movement, clipping or compressed RAW can bias results. Use the same exposure time within each pair.

## B. Measure response and saturation

Use one dark pair with a covered lens and at least six pairs of a uniform neutral target in increasing shutter time. Aim for 10–16 levels starting well above noise and ending with two visibly saturated levels for every channel. Each file must be distinct. Example table layout follows.

```text
dark	dark-a.cr3	dark-b.cr3
flat	01-a.cr3	01-b.cr3
flat	02-a.cr3	02-b.cr3
flat	03-a.cr3	03-b.cr3
flat	04-a.cr3	04-b.cr3
flat	05-a.cr3	05-b.cr3
flat	06-a.cr3	06-b.cr3
```

```bash
java -jar "$cli" calibrate-sensor series.tsv sensor.json
```

After rejecting excessive pair drift or spatial variation, the estimator checks for four levels within 5% of the first usable rate above ten dark-noise standard deviations. The last two levels must agree within 2% despite at least 25% longer exposure and the series must leave the linear range. Their average is the empirical saturation signal. Dynamic range is log2 of that signal divided by dark standard deviation. This is a measurement for the specific acquisition chain. The simple model does not account for temperature drift, changing dark current or spatially dependent clipping.

## C. Validate response models and calibrate Live view

The shot-noise fit holds the measured dark variance fixed and checks a nonnegative variance slope by leaving out one linear level at a time. If prediction fails to beat a constant read-noise baseline the slope is set to zero. RMSE values are in squared digital codes.

For independent experiments use `java -jar "$cli" fit-response samples.tsv iso-noise model.json`. Each row contains split, numeric x and numeric y. Supply at least four train, two validation and two test observations from separate runs. Use consistent units and keep the held-out x values within the training range. Available relations are `iso-noise`, `shutter-signal`, `aperture-sharpness`, `focus-plane`, `focal-falloff` and `preview-raw`. The linear baseline competes with square, square-root, logarithmic and reciprocal transforms where defined. Validation selects the basis. Only the test set determines the reported improvement. These exploratory fits do not change camera settings.

For a RAW zebra profile, enable exposure simulation if available. Fix white balance and picture style. Use a stationary, uniform neutral target. For every shutter setting, let the view settle, click **Save clean frame** in Live view, and immediately take a CR3 at that setting. The download contains the incoming image before guides and overlays. Pair manually and verify the setting did not change. One of the corresponding flat frames from B may be used. No embedded JPEG is substituted for a live frame.

```text
live-01.jpg	01-a.cr3
live-02.jpg	02-a.cr3
```

Provide 7–48 pairs, preferably at least 12 distinct brightness levels. Run the following with the exact camera profile ID shown on the Live view page.

```bash
java -jar "$cli" calibrate-live pairs.tsv sensor.json my-camera live.json
```

The central 20% of each dimension supplies the channel means. The green target uses the higher normalized green site. Regelsuche MinimumCover identifies a minimum subset witnessing low, middle and high responses in all three channels. The support array refers to one-based data rows. All usable levels contribute to the curves. A constant-brightness preview, ambiguous clipping, insufficient range or non-monotone response can make calibration impossible. Each curve must beat the direct RGB/255 baseline on held-out interior levels with RMSE at most 0.08 of full scale. Endpoints clamp outside the measured range. A neutral target cannot fully predict hue-dependent processing or local tone mapping.

In **Preview analysis**, load `live.json` in **RAW calibration**, confirm ISO, aperture, picture style and white balance, then select **RAW zebra**. Amber stripes show estimated risk in any channel. The threshold defaults to 90% of measured saturation. The browser checks the profile ID and curve validity. It cannot verify current shooting settings. Reload after a camera change. Verify on a separate exposure series including coloured objects before relying on the estimate.

## D and E. Reduce measured trials

Supply a forward sweep of registered CR3 frames. Each row gives the integer focus index and a filename. For HDR keep focus fixed. For a stack use nondecreasing indices. Keep the scene static. The software neither aligns moving subjects nor detects lens breathing.

```text
0	near-short.cr3
0	near-long.cr3
1	far-short.cr3
1	far-long.cr3
```

```bash
java -jar "$cli" plan-hdr fixed.tsv sensor.json 3 hdr.json
java -jar "$cli" plan-stack sweep.tsv sensor.json 8 stack.json
```

The frame budget is 1–48. The planner samples 32 × 32 Bayer cells per tile on a 4 × 3 sensor grid. Shadow coverage requires a tenth-percentile signal-to-noise ratio of at least five and usable shadow values below 95% saturation. Highlight coverage requires a 99th-percentile peak within 95% and sufficient signal. Stack mode also requires a noise-adjusted green gradient of at least 0.002 and 85% of the best observed tile detail. Textureless tiles may remain unresolved.

Regelsuche minimizes the number of trials covering both requirements in every tile. Only MINIMUM returns one-based selected data rows in capture order. UNCOVERED lists gaps. OVER_BUDGET and SEARCH_LIMIT produce no executable selection. The result is a subset of measured frames, with actual shutter times and focus indices. It does not drive the camera or guarantee a time limit. The portrait planner continues to handle facial regions and timing separately.

## Guided capture in Photographer

Open **Cameras → Live view → RAW calibration assistant**. Use one connected camera with sufficient battery and free space. Select manual exposure, a shutter speed between 1/2000 and 1/4 s, CR3, single shot, fixed ISO and aperture, manual focus, fixed white balance and picture style. Enable exposure simulation. Disable bracketing, automatic lighting changes and any other camera feed. Use a tripod and steady, flicker-free illumination. Set the target brightness so the fastest level is above the noise floor and the two slowest levels saturate all channels.

1. Select **Plan calibration**. Check the ISO, aperture, number of exposures and time range. CCAPI requires M and advertised writable Tv values. Canon USB uses the existing PTP shutter table and checks the reported setting at each level. The USB table does not guarantee body support. Unsupported settings stop the run.
2. Block all light without moving the camera. Confirm **Lens covered** to capture the dark pair.
3. Uncover the lens. Fill the frame with a uniform neutral target and confirm **Lens uncovered**. Leave the tab open. The browser requests one pair at a time. Stop takes effect between pairs. A lost response requires a new plan. Check the shutter manually after a disconnect.
4. Photographer saves each validated sensor and live profile together on the server. Use the per-ISO download links for backup. A successful fit at the original ISO enables RAW zebra once the preview confirms a matching exposure. The capture log lets you save individual clean previews and identifies their first CR3 and its noise partner. Preserve the originals separately if needed.

Each pair holds a direct camera lease. The server discards a warm-up frame, waits 700 ms and associates the next clean preview with the first exposure of the pair. It checks readback before both captures, rejects duplicate CR3 content and checks EXIF against the requested setting. It attempts shutter restoration after each pair, including failed captures. The server uses one temporary file during decoding, then retains only statistics and duplicate fingerprints. Idle tokens expire after 15 minutes. A failed fit leaves the previous profile unchanged. Check target uniformity, exposure simulation, lighting and coverage before repeating.

The preview represents the scene just before capture. There is no synchronized RAW video stream. Camera support depends on actual live view, shutter and original file transfer capabilities. Test a complete sweep on the specific body and firmware before relying on the result.

### All manual ISO values

Select **All advertised manual ISO values** before planning. The default remains a single sensitivity. Check the ISO list and maximum number of exposures before confirming. With 16 ISO values, one dark pair, 12 flat pairs and three independent control pairs per ISO, the run takes 512 photographs. Allow for card space, shutter count, battery life and camera temperature. Repeat the sweep separately for each desired aperture.

CCAPI uses the writable ISO endpoint and its numeric choices. USB uses recognized numeric codes in complete ISO enumeration events received during connection or polling. Auto, symbolic expansion modes and unknown codes are excluded. If Photographer cannot verify a usable list including the starting sensitivity, the all-ISO plan is unavailable. Try CCAPI or single ISO. Verify USB enumeration on the specific body before running unattended.

Cover once for all dark pairs. Uncover once for all flat pairs. The shutter window shifts toward longer exposures at lower sensitivities where supported, up to 8 seconds. Keep the target and lighting stable. Each pair attempts to restore the initial ISO, shutter, aperture and requested zoom changes. Inspect both after a transport error. Flat measurements that fail the quality checks are reported separately and the next ISO can proceed. A failed dark measurement or transport error ends the run. Completed profiles survive cancellation. A rejected measurement leaves the last successful profile in place.

### Profile storage and automatic matching

The default directory is `./data/calibration`. Override it with `camera.calibration.directory` or `CAMERA_CALIBRATION_DIRECTORY`. Docker Compose mounts the named volume `calibration-storage` at `/app/data/calibration`. Use a private, persistent filesystem with atomic rename support and include the directory in backups. A new accepted result replaces the pair of JSON profiles for the same key. Camera profiles and their measurements are shared by authorized users of this server.

Live view checks the current camera profile ID, device identifier, model, numeric ISO and aperture. The existing camera reader samples settings on demand. Allow a few seconds after changing settings. No nearest-ISO substitution or interpolation is performed. When readings expire, auto ISO is unresolved or a match is missing, automatic RAW zebra becomes inactive. Selecting a local live JSON file switches to manual mode. Re-enable **Match camera, ISO and aperture automatically** to resume server selection.

Assign separate camera profiles to different bodies, especially if a serial number is unavailable. USB and CCAPI can report different device identifiers. Calibrate each connection separately. Picture style, white balance, lens identity and exposure simulation are not verified by this lookup. Motor zoom position participates only when a readable and writable optical zoom endpoint exists. Keep them consistent or use distinct camera profiles for different setups.

## Validation, planning and interpretation

### 1. Independent control exposures

After fitting a single setup, the assistant takes three new pairs. It revisits measured levels near 10%, 50% and 90% green response in disjoint low, middle and upper bands. These are independent captures at previously sampled settings. They test repeatability on the same target. They do not measure performance on arbitrary coloured scenes. The six RAW images and three fresh previews stay outside the fit. Each preview is compared with both sensor samples. The maximum absolute channel error must be at most 12% of saturation and the pooled RMSE at most 8%. A rejected candidate cannot replace the last good revision. These thresholds are application defaults, not a sensor certification.

### 2. Adaptive repeat with Regelsuche

Check **Adaptive repeat with Regelsuche** when repeating a calibration without changing the target, light or framing. A matching previous full sweep is required. Regelsuche MinimumCover selects witnesses for low, middle and high responses in each channel, seven shutter intervals, the shortest level and both final saturation measurements. Additional points preserve the shoulder. The plan falls back to the full grid when a matching baseline or a proven cover is missing. Control captures remain mandatory. If a reduced fit fails, run again with the option off.

The synthetic Bayer regression in CalibrationInsightsTest uses a quadratic preview response, simulated dark noise and a saturation plateau. The full and reduced runs use freshly generated control samples with a one-code preview shift. A separate drift case must fail. This controlled comparison cannot establish camera-specific savings.

### 3. Aperture and optical zoom

Select **Read lens settings** and choose apertures. When the CCAPI optical zoom endpoint reports a writable integer range, enter positions separated by commas. After a successful run the assistant also offers measured focal lengths in mm mapped to these positions. Each setup is checked against the capture metadata. A change in reported focal length above 0.05 mm within the series invalidates the measurement. The live lookup distinguishes motor positions. Older profiles without a position cannot substitute for a known position.

Keep the extending lens unobstructed. Use a dark enclosure with clearance for the entire travel when measuring multiple zoom positions. Use apertures available throughout the chosen zoom range and turn off autofocus. Each combination adds a full series. The limit is 128 combinations per plan. USB uses candidate aperture codes with readback. For lenses without remote zoom use a separate camera profile per manual focal length.

### 4. Dynamic range

Open **Calibration library** in Live view. Select one body, bit depth, aperture, zoom and measured focal length. The chart plots the active revisions on a logarithmic ISO axis. Values are log2 of empirical saturation divided by dark standard deviation, separately for R, Gr, Gb and B. These measurements include effects from the acquisition and decoding pipeline.

### 5. ISO observations

The estimate of equivalent input read noise divides dark standard deviation in digital codes by the fitted slope of variance against mean signal. It requires a positive slope beating the constant baseline at all four sites. It assumes shot noise dominates the fitted slope. Denoising, compression and digital gain can bias it. The table shows the median of the four estimates.

Near-invariance requires at least three readings spanning one stop with no more than 10% spread in each channel. A possible gain switch requires a decrease of at least 25% in all four channels between adjacent samples. Missing estimates and ISO ratios above 2.1 interrupt the comparison. These heuristics do not identify sensor circuitry.

### 6. Expose to the right

With **RAW zebra** enabled, the assistant estimates headroom using the maximum estimated signal in the downsampled preview. It computes a shutter correction toward the zebra threshold using the larger of the observed control error and maximum channel fit RMSE as a margin. Positive corrections are capped at two stops and rounded down to thirds. A clipped preview prompts a reduction and another reading. A very dark preview gives no estimate. The overlay never changes exposure. Small highlights can be lost when resampling. Confirm important exposures against a CR3 capture.

### 7. History and rollback

**Refresh profiles** reloads measurements. The table compares each revision with the active version for that ISO using the minimum channel range. **High agreement** requires control RMSE at most 4% and peak error at most 8%. Older fit-only revisions have no independent validation. Export either JSON file or select **Restore** and confirm. Restoration archives the displaced version first and preserves the original measurement date. The profile directory contains active files and archived revisions. Include both in backups. History is retained until removed by the administrator.

### Measurement references

- [EMVA 1288 Release 4.0 Linear](https://www.emva.org/wp-content/uploads/EMVA1288Linear_4.0Release.pdf) describes the linear camera model and photon-transfer measurements. This workflow does not claim EMVA compliance.
- Photons to Photos documents [input-referred noise](https://www.photonstophotos.net/Charts/RN_e.htm) and [read noise in digital numbers](https://www.photonstophotos.net/Charts/RN_ADU.htm), including interpretation limits for digital gain.
