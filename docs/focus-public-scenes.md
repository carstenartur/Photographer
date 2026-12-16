# Replay ten public focus sequences without a camera

Use these real scenes to check whether a selection includes the detail you care about and whether that detail survives fusion. The three production fusion modes read exactly the same ordered inputs. The experiment runs locally and leaves camera commands, server limits and capture defaults unchanged.

## Run the comparison

Use Python 3.11+, JDK 25 and Maven 3.9+ from the repository root. Allow about 300 MiB per run for developed images, comparisons and reports. The separate download is about 6.4 MB.

```bash
CACHE="$HOME/.cache/photographer/focus-scenes"
python3 scripts/fetch_focus_scenes.py "$CACHE" --screen
focus_scenes() {
    mvn -B -pl app -am -Pfocus-pilot -DskipTests -Dfocus.heap=1100m \
        "-Dfocus.phase=$1" "-Dfocus.dir=$2" test
}
focus_scenes benchmark-suite "$CACHE/screen.json"
```

The downloader checks all 90 SHA-256 digests in the [scene manifest](../examples/focus-pilot/public-scenes.json). Add `--offline` to verify local copies only. A changed plan is never overwritten. The Maven profile reads local files. Normal CI uses generated controls and mocked downloads.

The source is the [dataset sample](https://github.com/learn2refocus/learn2refocus.github.io/tree/49e5ad222f08f1d5a1cf934c953be8b740fa4ab5/assets/dataset-sample) for [Learning to Refocus with Video Diffusion Models](https://learn2refocus.github.io/) by SaiKiran Tedla, Zhoutong Zhang, Xuaner Zhang and Shumian Xin (SIGGRAPH Asia 2025). Only the published smartphone JPEGs in `midsize/undistorted/RigCenter` are used. Generated comparisons are excluded. The photos and crops stay outside the repository. Check the authors' terms before sharing any images.

Each scene has nine 640 × 896 frames in focal-position order. We use the published coordinates and no additional pre-registration. Movement and scale changes can affect the measurements. The camera's original shutter order, exposure metadata and Canon lens behaviour cannot be inferred. No exposure savings are assigned. Use the [Canon RAW benchmark](focus-benchmark.md#reproduce-the-canon-experiment) for decoder and long-stack tests.

## Read the results

The last log line from the program names a fresh `suite-*` directory. Each row of `selections.csv` describes one method in one scene. Blank missing and uncertain counts indicate no selection. A selection with no labels marks every detail uncertain. The scene folders contain individual plans, image hashes, score curves, output PNGs, per-trial timings and the complete Spring MockMvc responses in `prefixes.json`.

- The suite dispatches every growing prefix through the [coverage endpoint](measurement-plans.md#focus-coverage). It checks the first covered prefix and final greedy and selected lists against the 64-pixel offline scan at threshold 0.3. There is no network transport.
- SML measures the sum of absolute horizontal and vertical second differences inside each requested region. The existing SML selector uses a rise from the preceding low and a covering subset of near-peak positions. Its separate stop rule needs two subsequent lower responses.
- `SML_BRACKET` uses the full range of each SML curve. If any range is less than the larger of 0.25 and 20% of the minimum, it declines the selection. Otherwise it keeps every position tied for the regional maximum plus its immediate neighbours within the sweep, deduplicated and sorted. This includes endpoint peaks. The method gives no stop advice or minimum-size guarantee.
- `timings.csv` pairs each selection with the full stack **in the same fusion mode**. It compares the median full merge against the median of the three trial-wise sums of selection and reduced merge times, after warmup. A positive saving means faster. Measurements include reading cached PNGs and encoding the result. Initial JPEG preparation, HTTP checks and review are separate. PNG hashes must repeat within each mode and input list.

### Regional scores and failure cases

Each scene writes `regions.json` for Pixel, Regional and Adaptive with the full set, SML and SML_BRACKET. Look up the zero-based source indices against `inputSha256`. Each render records the PNG hash. If a selector abstains, the score refers to the same mode's full output and `fallback` is true.

The mean gradient averages absolute horizontal and vertical differences of integer luma over all adjacent pairs in the box. Divide by the largest source gradient for that box across all frames. A flat source set gives a null ratio and increments `unevaluableComparisons`. A ratio above one can reflect artifacts or noise. The double-contour check runs on a separate copy at the same coordinates as the first selected frame. The field `suspectedDoublePixels` counts only split steps supported by the first exposure within the crop. It never rewrites the PNG. Residual shifts and edges crossing a crop boundary can affect both measures.

On 16 December 2026 the pinned 90 JPEGs yielded 180 evaluable comparisons (20 regions × 3 modes × 3 selections), zero missing ratios and zero full-stack fallbacks. Median ratios over the 20 regions follow.

| Fusion | Full | SML | SML_BRACKET |
|---|---:|---:|---:|
| Pixel | 1.2200 | 1.0877 | 1.1504 |
| Regional | 0.9331 | 0.9970 | 0.9458 |
| Adaptive | 0.8799 | 0.9708 | 0.8975 |

The first-exposure check flagged two pixels in `scene5` at (448, 64) with Adaptive SML_BRACKET. It flagged none in the other 179 comparisons. In particular, it missed the previously observed edge artifacts on the white lettering in `scene9` at (448, 0). That Adaptive SML_BRACKET output used frames 1, 2, 3, 5, 6 and 7 and scored 0.9592. Neither a near-unit ratio nor zero flagged pixels certifies a clean result. The [generated controls](focus-pilot.md#edge-and-line-controls) measure signed line contrast separately.

### Replay the Gallery edge guard

The suite also runs [Adaptive · suppress double edges](web-interface.md#suppress-doubled-edges-in-the-gallery) over the complete image for each Adaptive selection, outside the timed trials. Compare `GUARDED-SML_BRACKET.png` with `ADAPTIVE-SML_BRACKET.png`, for example. The `guardedChanges` field counts changed RGB pixels in each region and is null for Pixel and Regional. This comparison includes alignment, the original split-step correction and the new check for isolated bright peaks.

After the registration change in #524, all 90 unguarded PNG hashes matched the previous run on the same inputs. Across 60 Adaptive region comparisons the optional guard changed 19 pixels in nine regions, counting repeated selections separately. In the first `scene9` SML_BRACKET region the original detector found zero. The new pass changed seven pixels at x = 481, y = 7–12 and 28. Each exceeded both horizontal neighbours by 12–18 luma levels. The strongest aligned source segment showed no matching peak beside the main stroke. After interpolation none exceeded both neighbours.

This measures suppression of a particular echo. It cannot certify the entire lettering or establish that every other correction is desirable. The horizontal check skips segment boundaries and can confuse real fine detail with an echo if its selected source lacks that detail. Inspect both outputs at native scale.

## Run an independent review

The optional `--screen` plan contains an exploratory visual screen by a single AI reviewer. Two 64 × 64 details per scene were chosen using the first position. Native crops were compared in shuffled order before inspecting algorithm scores. S denotes relatively clear detail, B visibly less distinct and ? uncertain. These are relative judgments, with no calibrated resolution target. They never enter the selector.

For new ratings, omit `--screen` and use the [two-reader rating protocol](focus-pilot.md#independent-review). Keep the keys, plan and scores away from the readers. The first run provides the source packet. After both readers return their completed source sheets, generate a fresh plan from their judgments.

```bash
python3 scripts/fetch_focus_scenes.py "$CACHE" --offline
focus_scenes benchmark-suite "$CACHE/unrated.json"
# Set RUN to the directory printed above. Collect both sheets in its source folder.
focus_scenes suite-labels "$RUN"
focus_scenes benchmark-suite "${RUN}-reviewed.json"
# Set REVIEW to the new output directory. Collect both sheets in its comparison folder.
focus_scenes suite-review "$REVIEW"
```

The second run pairs anonymous outputs with the first source judged sharp by both readers for each detail. A missing reference requires an indeterminate verdict. Disagreements remain indeterminate. The program checks crop hashes and saves both votes and consensus in `review.json`. Use the keys to identify detail and method after review. Evaluate the full result first. A failed or uncertain full reference cannot establish preservation by a shorter stack. For calibrated acquisition claims use the separate [held-out study](focus-pilot.md#plan-a-private-study).

## Test a threshold on unseen scenes

After a rated suite finishes, set `RUN` to its output directory and run the following command once.

```bash
focus_scenes suite-calibration "$RUN"
```

This optional check requires each detail to match one complete 64 × 64 tile. It verifies the plan and cached crop hashes, then recalculates the ImageJ tile responses. Each fold holds out one whole scene. The remaining scenes define two bounds in `calibration.json`.

- `maxRejected` is the highest response labelled blurred or uncertain. To exclude both, a threshold must be strictly higher than this value.
- `minBestSharp` is the smallest of the best sharp responses across training regions. A threshold above it loses all sharp examples for at least one region. Missing sharp evidence reduces the bound to zero.

A separating value exists only when the second bound exceeds the first. Otherwise `separation` stays null. `coverageLimit` deliberately tests the upper bound alone when positive, even if it admits blurred frames. Compare `firstCovered` with `reference.earliestPossible` and `reference.earliest` in the held-out scene. All counts refer to the supplied order. This diagnostic never changes the application threshold.

## Exploratory results on 15 December 2026

Ten series contributed 180 region observations. The visual screen marked 41 clear, 115 blurred and 24 uncertain. Each of the 90 prefix requests matched the offline first-coverage result. The final subsets matched for all ten series. Two runs produced the same decisions for all 130 scene and method combinations and identical PNGs for common fusion jobs.

| Method | Scenes with a subset | Total inputs to fusion | Required regions with a clear source in the selection |
|---|---:|---:|---:|
| 64 px tiles, threshold 0.3 | 0/10 | — | — |
| SML | 10/10 | 17/90 | 20/20 |
| SML with neighbours | 10/10 | 49/90 | 20/20 |
| SML every fourth position | 4/10 | 5 in those four | 1/8, with four uncertain and three missing |

All ten training folds lacked a separating threshold. Using the coverage bound alone (0.00590 to 0.00752) admitted a clear source for 19/20 regions, along with seven blurred and 17 uncertain observations. Nine series reached coverage. In `scene9`, coverage was reported at position 5 while the small white print on the orange card was blurred through position 5, uncertain at 6 and clear at 7. Lowering a global threshold would therefore give premature advice on this example.

### Processing times

The following values are medians over ten scene-level results on a shared Linux host with Java 25.0.5, nine available processors and an 1100 MiB heap limit. The final column is the median of the ten **paired** percentage savings. It can differ from the percentage calculated using the two median times. The timings are descriptive and hardware-dependent.

| Fusion | Full, ms | SML including selection, ms | SML with neighbours, ms | SML faster | Paired SML saving |
|---|---:|---:|---:|---:|---:|
| Pixel | 362.0 | 277.5 | 385.2 | 9/10 | 25.9% |
| Regional | 325.4 | 261.4 | 343.0 | 10/10 | 21.0% |
| Adaptive | 706.2 | 318.1 | 523.4 | 10/10 | 55.7% |

See the [per-scene timings](../examples/focus-pilot/public-timings.csv). These are cached processing comparisons. All 90 inputs were needed for the two retrospective selections. Including neighbours seldom helped throughput here.

### What the selected inputs do not establish

A second visual screen compared the full stack and both reduced stacks across three fusion modes in randomized order against the first clear crop. Inspect these reproducible 64 × 64 areas at native size, with coordinates measured from the top left.

| Scene | Top left | What to inspect |
|---|---|---|
| `scene4` | (384, 576) | The light petal has an extra contour against the dark background in `ADAPTIVE-full.png`. |
| `scene5` | (448, 64) | The small MAX lettering has visibly repeated outlines in `ADAPTIVE-full.png`. Compare the single selected exposure. |
| `scene9` | (448, 0) | The white lettering also shows edge artifacts in `ADAPTIVE-SML_BRACKET.png`. |

For Adaptive, a shorter stack can change the reference exposure and hence the coordinates. Differences may involve residual motion, registration, resampling or blending. A visually poor full result cannot certify a reduced result. The sample is useful for finding failure cases. It provides no two-reader verdict, general image-quality equivalence or evidence for stopping a Canon sequence early.

## Replay the Gallery area selection on original JPEGs

The Gallery lays about ten cells along the shorter side and at most twenty on the longer side. With these 640 × 896 originals, its 10 × 14 cells coincide with the pilot's 64-pixel boxes. The diagnostic also tries a coarser 8 × 8 grid by selecting the cells containing the same detail centres. To reproduce, set `RUN` to the completed public `--screen` suite above. Use an absolute path and keep the original JPEGs in its parent directory.

```bash
mvn -B -pl app -am test -Dtest=FocusAreaReplayTest -Dsurefire.failIfNoSpecifiedTests=false \
    "-Dfocus.area.replay=$RUN"
```

This invokes the file processor with `ADAPTIVE_AUTO` using a 512 MiB decode budget. The timed interval includes opening, decoding and scoring the JPEGs, rereading the selected inputs, fusion and PNG encoding. It excludes transport and UI. One warmup precedes three trials with rotating order. The test checks repeated PNGs and agreement between the exact selection and the earlier pilot. The printed CSV records the individual trials.

On 15 December 2026 the full stacks used all 90 JPEGs. The 8 × 8 comparison kept 25 images and included a clear source for 18 of 20 details. The current grid kept 17 and covered all 20. The paired median processing saving was 61.8% with the current grid in the instrumented Maven run. An earlier two-way run without test instrumentation measured 57.0%. Both used the same shared Linux host with Java 25 and nine visible processors. The grid was refined after inspecting these examples. They remain development data. Performance on full-resolution RAW, unmarked detail and final optical quality require separate checks.

## Test by depth and imposed motion

For the separate per-pixel depth/refocus comparison, including the frozen 12-pixel baseline,
multiscale responses, edge-aware smoothing, RGB16 rendering and memory measurements, use
[the depth/refocus replay](focus-depth-refocus.md). The tests below assess selection and
fusion stability; their gradient-retention scores are not depth-estimation accuracy.

The optional [mDFF test split](https://github.com/MaximilianStaab/mDFF) by Caner Hazirbas, Sebastian Georg Soyer, Maximilian Christian Staab, Laura Leal-Taixé and Daniel Cremers accompanies [Deep Depth From Focus](https://arxiv.org/abs/1704.01085), ACCV 2018. The data are licensed under [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/). The downloader reads only the contiguous test arrays of the published HDF5 revision, about 444 MB. It checks the byte ranges and the [42 SHA-256 values](../examples/focus-pilot/mdff.sha256). Training and validation data remain on the server. No photographs are included in Git.

```bash
DEPTH="$HOME/.cache/photographer/mdff"
python3 scripts/fetch_focus_depth.py "$DEPTH"
mvn -B -pl app -am test -Dtest=FocusDepthReplayTest -Dsurefire.failIfNoSpecifiedTests=false \
    "-Dfocus.depth.replay=$DEPTH"
```

Use `--offline` to verify the cache without downloads. The test prints a path to a new CSV. It uses 21 scenes with ten 552 × 309 images each. The order in the file is used only for retrospective analysis. No chronological focus sweep or camera stop can be inferred.

- On each grid, keep cells with at least 80% finite positive depth samples. Rank the cells by median depth and use the nearest ranks to the 10th, 50th and 90th percentiles. Selection uses only the RGB data within those cells. Changing grids can change the locations.
- For each location, compare the best Tenengrad response among the retained sources with the best response among all sources. This Sobel-based measure and SML both respond to texture and noise. A ratio near one cannot establish optical sharpness. Depth selects regions independently of colour and does not provide sharpness labels.
- Separately fuse all ten images for each mode. Keep the first stationary and shift later frames alternately three pixels right and left with replicated boundaries. Measure mean absolute luma change within each cell relative to the same mode on the unperturbed stack, excluding three columns on each side. Smaller values indicate stability under this perturbation. An already blurred baseline can also be stable.

| Grid | Retained frames including fallback | Full stack fallback | Lowest retained gradient ratio on reduced stacks |
|---|---:|---:|---:|
| 8 × 8 | 56/210 | 3/21 | 0.922 |
| 18 × 10 (Gallery) | 36/210 | 0/21 | 0.936 |

The following medians cover the 63 Gallery cells. Both registration methods adjusted all 189 perturbed frames. The original Adaptive mode was the most stable in this test. Fixed alignment remains an explicit choice for input that is already registered.

| Method | Adjustments on unperturbed input | Median absolute change in luma (0–255) |
|---|---:|---:|
| ADAPTIVE | 171/189 | 0.82 |
| ADAPTIVE_AUTO | 21/189 | 1.91 |
| ADAPTIVE_FIXED | 0/189 | 6.17 |

### Check four parts per area

Add `-Dfocus.quarters=true` to either replay command. The JPEG comparison replaces the 8 × 8 alternative with four quadrants per marked Gallery cell. The depth test repeats the selection on the four quadrants of each original target and still measures the original target as a whole. Each quadrant must have enough focus evidence or the full stack is kept. The grid name in the depth CSV ends in `/4` for this option.

An exploratory check withheld one clear source at a time before selection. In `scene3`, withholding position four left position three as the only clearly rated view of the thin twig. A single cell selected position five for that area, where the twig was uncertain. Splitting the cell retained position three as well. This case motivated the option and cannot serve as independent validation.

On the complete JPEG sets the finer check retained 30/90 images. On the 18 × 10 mDFF layout it retained 88/210 including four full-stack fallbacks. The lowest Tenengrad ratio on the 17 reduced stacks was 0.962. The extra work makes this a choice for small features that share a marked area with other structures.
