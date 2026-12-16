# Can a shorter focus stack keep the required detail?

[Focus coverage](measurement-plans.md#focus-coverage) optimizes a rule about tiles. Test the actual detail independently before changing capture defaults. This offline experiment addresses [issue 493](https://github.com/carstenartur/Photographer/issues/493). It never connects to a camera.

For a camera-free comparison on real photographs, start with the [public scene replay](focus-public-scenes.md). It includes a separate path for two independent readers.

## Reproduce the failure

Run from the repository root with Java 25 and Maven 3.9+.

```bash
mvn -B -pl app -am -Pfocus-pilot -DskipTests test
```

The profile runs a test-classpath program during the Maven test phase. The command prints a fresh directory under `app/target/focus-demo`. Open `report.json`, `results/distractor/full.png` and `results/distractor/prefix.png`. The generated `study.json` and `settings.json` double as input templates. The small regression runs in normal CI as `FocusPilotTest`.

The synthetic target is eight black/white line pairs in one 64 × 64 tile. In the first exposure, a checkerboard outside the required detail passes the 0.3 threshold. Frame 2 is flat in the target region. Only frame 3 resolves the lines. A separate control never resolves them. Both have a certified one-frame tile cover.

| Advised prefix (frame 1) | Sharp reference (frame 3) | Full Photographer merge |
|---|---|---|
| ![Checkerboard at left, blank target at right](../examples/focus-pilot/prefix.png) | ![Eight line pairs in the target region](../examples/focus-pilot/reference.png) | ![Checkerboard and resolved lines](../examples/focus-pilot/full.png) |

| Synthetic series | Independently sharp prefix | Advice | Full fusion contrast | Prefix / greedy / selected contrast | Verdict |
|---|---:|---:|---:|---:|---|
| Distracting texture | 3 | 1 | 1.0 | 0 / 0 / 0 | Premature stop, lost lines in all three alternatives |
| Incomplete control | None | 1 | 0 | 0 / 0 / 0 | False stop, inadequate fusion reference |

The independent Fiji full-stack variance check also retained contrast 1.0 on the distractor example. The fixture uses contrast above 0.9 as an independent oracle for this known pattern. It fills both rating sheets automatically. These are engineering checks. They provide no estimate of the failure rate on Canon photographs. The two apparent exposures saved in the first row receive zero credit.

### What changes when the measurement follows the detail?

The same demo writes `detail-advice.json`. Both rules use normalized Laplacian variance at 0.3. Each step adds only the current frame to the previous maps. The independent target check requires signed contrast above 0.9 at the known light and dark columns. Each record includes coverage after every prefix, the first one-based stop or null, the outcome and elapsed nanoseconds for the complete pass including PNG encoding and map calculation.

| Control | First resolved | Whole tile (64 × 64) | Detail (16 × 32) | Detail, vertical lines required |
|---|---:|---|---|---|
| Checkerboard outside the detail | 3 | 1, early | 3, on time | 3, on time |
| Incomplete series | None | 1, false stop | No advice | No advice |
| Horizontal stripes in place of vertical lines | None | 1, false stop | 1, false stop | No advice |

A smaller region removes the distraction outside the target. It still responds to the wrong orientation inside the target. The optional `lineOrientation=VERTICAL` check in [coverage analysis](measurement-plans.md) rejects the horizontal substitute. Other vertical textures may still pass. These controls do not establish safe stopping for photographs. Camera settings and capture logic are unchanged.

### Edge and line controls

`edge-controls.json` records three exposures shifted horizontally by 0, +3 and −2 pixels, with horizontal box blur radii 2, 0 and 1. Undo each known shift before fusion. The reduced stack drops the only sharp exposure. At contrast steps of 80 and 220, measure two signals at fixed locations.

- The split score divides the smaller of two positive edge steps by the original step height. It maximizes over pairs at least three pixels apart with net intermediate variation at most 5% of the original step. Clean and deliberately doubled controls score 0 and 0.5. Blur can also produce a response.
- Lost contrast is one minus the signed mean difference of eight light and dark stripe pairs divided by the original step height. Above 100% the stripe polarity has reversed at the measured locations.

| Mode | Full loss at 80 / 220 | Reduced loss at 80 / 220 |
|---|---:|---:|
| Pixel | 0% / 0% | 66.3% / 66.8% |
| Regional | 0% / 0% | 66.3% / 66.8% |
| Adaptive before #524 | 159.4% / 159.5% | 122.5% / 121.8% |
| Adaptive | 62.5% / 0% | 93.8% / 93.6% |
| Adaptive Fixed | 62.5% / 0% | 93.8% / 93.6% |

The Adaptive split score fell from 0.2 to zero in all four cases. Before accepting a transform, registration now compares sampled 4 × 4 averages with and without motion. It discards a shift when the stationary match has an RMS error below eight luma levels and the shift more than doubles the mean squared error plus one. Averaging suppresses the four-pixel grating so that its phase cannot overrule the broad edge here. Patterns without such landmarks can remain ambiguous. The remaining contrast loss depends on the input. This is a counterexample to treating a complete adaptive fusion as a guaranteed sharp reference.

## Check the RAW path

```bash
mvn -B -pl app -am -Pfocus-pilot -DskipTests -Dfocus.phase=raw-smoke test
```

This develops the two ISO 125 [PowerShot G5 X Mark II fixtures](cr3-fixture-audit.md) in capture order, `sample-wide.cr3` followed by `sample-tele.cr3`. The ISO 400 fixture `sample.cr3` shows another scene. It tests a fixed 512 × 512 crop at (2400, 1600), exports its registered frames and measures the full colour merge. The default 0.3 threshold left all nine requested tiles uncovered on both prefixes. `smoke.json` contains the reports and timings. The optional Fiji command below also accepts this output directory. Focus steps, firmware and independent optical judgments are unavailable for this check. Exclude these files from pilot conclusions.

For comparisons on disk beyond the HTTP frame limit, see the [long-stack benchmark](focus-benchmark.md).

## Plan a private study

1. Mount the G5 X Mark II on a tripod. Lock exposure, lighting, framing and development. Include a slanted line chart or small print at several depths. Cover fine texture, reflections and low texture with high-ISO repeats. Aim for two distinct calibration subjects and two different held-out subjects per condition. Include incomplete negative controls. Always capture past any advisory.
2. Assign one opaque `subject` per physical subject. Keep every repeat and RAW/JPEG pair in its split. Use a separate series for each rendering and reuse the same `exposureId` for the paired images of one shutter release. The checker rejects conflicting subjects for identical files or exposure IDs, repeated frames in a series, mixed RAW/raster series and subjects crossing splits. Different IDs for related photographs still require manual review.
3. Before computing scores, define the required detail in every region, an explicit criterion for resolving it, and which defects would be material. Choose the fixed crop from the first frame and leave a registration margin. Preselect representative series for Fiji. Record the software commit, machine alias and Fiji recipe. Use an external private directory. Keep originals, paths, metadata, keys and working files out of Git. A new PNG drops source metadata, but visible content can still identify people or locations.
4. Copy just the two input templates from a demo and replace the example values. Use a unique `id` made of letters, digits, hyphens or underscores for each series. Record camera model, firmware, connection, focal length, aperture, exposure, ISO, lighting, focus order and per-frame steps. Enter the frames in acquisition order. Use honest metadata and keep the original file extensions. Paths are relative to the study directory or absolute.

Each `detail.box` is a half-open rectangle in pixels relative to the registered crop. Every tile intersecting any required rectangle enters the request once. For a line target, define `target.light` and `target.dark` as rectangles **inside that detail**, relative to its top-left. Choose fixed stripe interiors before looking at scores. Otherwise set `target` to `null`. The keys record signed contrast (L − D)/(L + D) from mean display luma, with `null` for a zero denominator. This is a relative display-space check. It cannot replace a resolution judgment.

### Registration and limits

For stationary tripod scenes with magnification changes, identify two fixed landmarks in the first and current frames. Set `scale` to their current distance divided by their initial distance. For a landmark at (x, y) in the first image and (u, v) now, set `dx = u − scale × x` and `dy = v − scale × y`. Check alignment on additional landmarks. Frame zero uses (1, 0, 0). Use only those two frames to obtain each transform. Never optimize the crop or registration against the whole series. Record residual error in the study notes. Reject scenes with parallax, rotation or motion that invalidate this model.

The pilot decodes CR3 with `Cr3DecodeOptions.rawProcessed()`, maps the fixed crop by bilinear interpolation into eight-bit RGB and applies the same mapping for review, coverage and fusion. It rejects padding outside the image. No embedded preview fallback is used. Inspect at 1:1, without resizing or sharpening. Registration can itself alter contrast.

Use 1–48 frames and at most 16,384 tiles per series. Bound the total registered PNG payload using `uploadMiB` (normally 50, maximum 256). Leave room for multipart headers if transferring to a server. Reduce the predeclared crop before the study if necessary. Never discard the tail of a series to fit. Set `repetitions` to an odd count of at least three. Increase `-Dfocus.heap=3g` if needed, consistently across phases.

## Run the phases

From the repository root, set `PILOT` to an absolute private directory containing your two input files. The following Bash helper runs one phase at a time.

```bash
PILOT="$HOME/photographer-study"
focus_pilot_phase() {
  mvn -B -pl app -am -Pfocus-pilot -DskipTests \
    "-Dfocus.dir=$PILOT" "-Dfocus.phase=$1" test
}
focus_pilot_phase prepare
```

| Phase | Action and result |
|---|---|
| `prepare` | Hash the originals, validate splits and generate anonymous native-size crops in `source/`. Keep `inputs.json` and `source-key.json` with the coordinator. |
| `calibrate` | After source review, run only `CALIBRATION` series. Inspect `calibration.json`. Tune `blockSize`, `threshold` and `maxSearchNodes` in `settings.json` on these subjects alone. Repeat this phase for the final settings. |
| `freeze` | Seal the settings, study, input hashes, software identifiers and both source judgments in `manifest.json`. Archive the manifest and its SHA-256 separately before replay. |
| `replay` | Dispatch each successive prefix of `HELD_OUT` series, then merge and time every available variant. Keep `replay.json` and `results/` hidden from readers. Run the independent Fiji recipe now for each flagged series. |
| `blind` | Check the outputs and produce `comparison/`. Give readers only these randomized crops, their paired sharp reference crops, the criteria and blank rating sheets. |
| `report` | After both sheets are complete, write `report.json`. Keep both keys for auditing the crop hashes, findings and measured contrasts. |

Run, for example, `focus_pilot_phase replay` after freezing. To repeat a frozen replay, copy the private inputs, `source/`, `source-key.json`, `inputs.json` and `manifest.json` into a fresh study directory with the same paths and software. Preserve the originals. The runner checks for accidental changes. The coordinator remains responsible for protecting the keys, recording versions and keeping the held-out results sealed.

### Independent review

Give two readers separate copies of the packet, each with a fresh sheet. Read files in token order, blind to frame number, method and results. The criterion for each token is in `criteria.json`. In each `ratings` map, replace the empty array for each token with a judgment. Bring back one completed `reader-1.json` and one `reader-2.json` to the corresponding packet directory.

- Source labels are exactly one of `["SHARP"]`, `["BLURRED"]` or `["INDETERMINATE"]`.
- For fusion compare `<token>.png` to `<token>-ref.png`, the first independently sharp example. Use `["OK"]`, `["INDETERMINATE"]` or one or more material defects from `LOST_LINE`, `LOST_LETTERING`, `LOST_DETAIL`, `HALO`, `SEAM` and `DOUBLE_EDGE`. Where the sharp reference is absent, use `["INDETERMINATE"]`.
- Readers should revisit ambiguities before unblinding. Disagreement or unresolved uncertainty remains indeterminate. Missing entries stop the analysis. Keep visibly identifying material private even if metadata has been removed.

## Independent Fiji comparison

The optional [Java launcher](../examples/focus-pilot/FijiVariance.java) calls the variance method of [Fiji Extended Depth of Field](https://imagej.net/plugins/extended-depth-of-field) directly. It runs outside the Maven reactor. Record your installation and artifact hashes in `fijiRecipe` before preparation. The tested recipe used the [BIG-EPFL update site](https://sites.imagej.net/BIG-EPFL/) and ImageJ 1.54j.

| External artifact | SHA-256 for the tested plugin build |
|---|---|
| Extended_Depth_Field-2.0.1.jar | `6f6b4a5d2bcfa4f5763c6ba4c0d2fee7abe9f67c7fff4a1e023985a6679a848c` |
| imageware-2.0.0.jar | `5f682b630a707151aebb76850a865132a98b862e9d193286f535caaf84de83e9` |

Set `FIJI` to the Fiji installation and `SERIES` to the private replay directory for a flagged series. Adjust the ImageJ JAR filename for your recorded installation.

```bash
SERIES="$PILOT/results/seriesA"
java -Djava.awt.headless=true \
  -cp "$FIJI/plugins/Extended_Depth_Field-2.0.1.jar:$FIJI/jars/imageware-2.0.0.jar:$FIJI/jars/ij-1.54j.jar" \
  examples/focus-pilot/FijiVariance.java "$SERIES"
```

The launcher takes the full ordered PNG sequence from `frames/`, uses a 5 × 5 local variance window on display luma, then copies the RGB pixels from the selected slices into `fiji.png`. Use the same settings for each representative series. This full-stack cross-check receives blind quality scores only. Its startup and file I/O do not enter the Photographer timing comparison.

## Interpret the results

`replay.json` includes every multipart POST response from Spring MockMvc at `/api/v1/analysis/focus-coverage`. Each request contains only the registered prefix available at that point. The pilot exercises parameter binding, decoding, scoring, the pinned Regelsuche solver and JSON responses locally. It excludes network transport, server authentication and servlet upload parsing.

- The reference is the maximum over details of their first independently sharp frame numbers, counting from one. `earliestPossible` also allows indeterminate frames. A missing possible prefix means a definitely incomplete sequence. A null advisory means no stop. Keep early stops, false stops on incomplete series, on-time, late, missed, correct abstentions and uncertain judgments separate.
- A full-stack `UNCOVERED` report supplies no covering subsets. `SEARCH_LIMIT` supplies an incumbent without a proof of minimum size. The selected indices are zero-based and sorted into capture order before fusion. The first exposure can itself be a valid one-frame candidate.
- Each method has a warmup. Trials rotate merge order. The full baseline includes file read, RAW development, registration, Photographer’s streaming colour merger and PNG encoding. The selected workflows add registration and encoding of the analysis inputs plus one full selection request. The prefix adds those inputs through the stop and every request through that step. All methods redevelop their own fusion inputs. The measured boundary excludes manual landmark placement, review and writing the final file. This is a serial, registered-crop experiment. For throughput of the parallel stored-stack service see the [RAW benchmark](cr3-benchmarking.md#full-raw-focus-stacks).
- `observedSavingNs` is the full median total minus the method median total. Negative means slower. Only timely or late advice on fully judged complete series can contribute projected exposure savings. Full-stack greedy and selected subsets always require every exposure.
- Inspect `report.json` by subject, condition and ISO. Group totals count **series**. The subject list identifies repeats and pairs. Use complete series as the denominator for missed stops, incomplete controls for false stops, and all series for subset status. Report uncertain cases, source and fusion judgments, unavailable workflows and evaluable comparisons separately. Never count repeats as additional independent subjects.
- Require zero premature or false stops and fewer exposures for a capture claim. For each processing claim require lower median total time, no missing required detail and no material artifact on any evaluable held-out subject. Inspect each candidate against both the full output and the sharp source. An inadequate full reference or unresolved judgment leaves the comparison inconclusive. A counterexample is evidence against the claim. A small or unresolved pilot cannot justify changing defaults.

The independent checks follow the motivation of [Ballesteros and Garzón (2026)](https://doi.org/10.1111/jmi.70161). Their microscopy setting differs from a Canon camera stack.
