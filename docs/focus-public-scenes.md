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
