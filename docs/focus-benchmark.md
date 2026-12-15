# Comparing long focus stacks on disk

Use the [optical pilot](focus-pilot.md) to review camera images blind and replay the actual HTTP service. Use this benchmark to compare focus measures, stepping and fusion methods on ordered files, including sequences longer than 48 frames. Both use Photographer's RAW development, coordinate mapping and colour merger. The benchmark never uploads a file or moves a lens. The [HTTP service](measurement-plans.md#focus-coverage) retains its existing limits.

For a batch comparison of the three production fusion modes on short sequences, see the [public scene replay](focus-public-scenes.md).

## Start with known answers

From a checkout with Java 25 and Maven 3.9+, run

```bash
mvn -B -pl app -am -Pfocus-pilot -DskipTests -Dfocus.phase=benchmark-demo test
```

Open the printed directory. Each of `complete` and `incomplete` has an input plan, 65 generated frames and a fresh `comparison-*` directory. Start with `summary.csv` and `report.json`. Frame numbers below start at one. File indices and all index lists start at zero.

The complete sweep contains three groups of bars, with peak contrasts at frames 11, 33 and 55. Each has three acceptable exposures by construction. The amplitudes are 120 at the centre, 96 one step away and at most 72 elsewhere. The reference requires at least 96. Integer noise of up to two grey levels is added with a fixed seed. A checkerboard beside each required detail appears in the first exposure. In the incomplete control the final group of bars never appears.

| Method | First advice on complete sweep | Required details absent from the selected inputs | Advice on incomplete sweep |
|---|---:|---:|---|
| 64 px tiles | 1 | 3 | 1 |
| 32 px tiles | 54 | 2 | None |
| 16 px tiles | 53 | 3 | None |
| Regional Laplacian, SML or Haar | 57 | 0 | None |
| SML_BRACKET, retrospective | N/A | 0 across nine selected frames | N/A |
| Tenengrad | None | No cover | None |
| SML with adaptive steps | 30 sampled exposures | 0 | None |
| SML every fourth position | 17 sampled exposures | 2 | None |
| Half-size SML | 57 | 1 | 55 |
| Quarter-size Tenengrad | 10 | 2 | 10 |

All details are first available at frame 54. An on-time stop leaves the entire prefix available for fusion. A minimum cover computed later can discard two essential details even with the same tile rule. A centred Sobel derivative also vanishes inside the finest alternating one-pixel bars. Inspect contrasts and source coverage separately. Adaptive stepping can retain an acceptable source while missing the peak contrast.

## Reproduce the Canon experiment

The optional source is [Focus Stack Sample by jjjsood](https://huggingface.co/datasets/jjjsood/focus-stack-sample), licensed under [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/). It contains a single macro sweep with a Canon EOS R5 Mark II and RF 100 mm F2.8 L Macro. The helper fetches the original CR3 files at revision `0f8256edf2d2e3f1f1ea162f78a8bca36eb6915c`. Keep the cache outside Git. Retain the source attribution, licence and a description of processing when sharing derived images.

```bash
CACHE="$HOME/.cache/photographer/focus-r5"
N=65
python3 scripts/fetch_focus_stack.py "$CACHE" --count "$N"
mvn -B -pl app -am -Pfocus-pilot -DskipTests \
    -Dfocus.phase=benchmark "-Dfocus.dir=$CACHE/r5-$N.json" test
```

Python 3.11+ uses only the standard library. The helper verifies the pinned SHA-256 of the publisher's checksum list, then verifies each cached file. Interrupted runs reuse complete files. A temporary download replaces a corrupt entry only after verification. Use `--offline` to prohibit network access or `--workers 2` to reduce concurrency. Repeating the command preserves any edits to the existing plan. Maven does not initiate a dataset download.

Use `N=999` and repeat both commands for all positions. Allow about 9 GB for the originals plus space for developed crops on each run. The default 65 positions sample the entire sweep, including both endpoints. A sample omits intermediate positions and cannot establish the earliest safe stop of the full sweep. Both plans describe **one subject**. Files from this sweep cannot supply independent calibration and test populations.

### Exploratory Canon result

On the evenly spaced 65-frame sample only quarter-size Tenengrad advised stopping. It advised after 36 samples and selected the middle file, `frame_499.CR3`, for the three adjacent regions. This method was added after examining noise in the first run. It fails the fine-line control above. The sample serves as development data. There is no independent optical verdict or projected capture saving.

On a Java 25.0.5 Linux run with nine available processors and a 3 GiB heap limit, preparing the 65 crops took 13.2 s. The median full merge took 642 ms and the pyramid took 1,004 ms. The apparent 279 ms processing saving for the quarter-size selection includes the cost of analysing the cached crops. It says nothing about whether one frame retains the required detail. Use the same input hashes and a dedicated machine to compare performance.

The median absolute diagonal response in the three regions was approximately 1.00, 1.00 and 0.93 across source frames. It rose to 5.01, 4.71 and 12.49 after the pixel-wise merge. The pyramid produced 2.79, 2.65 and 3.00. Inspect flat areas for amplified noise and textured areas for lost detail before preferring either merge.

### Adaptive fusion on the Canon sweep

The [Gallery example](web-interface.md#merge-a-focus-stack) uses the 65-frame subset of the 999-frame EOS R5 Mark II sweep above. Both runs use the same subject. The results describe this development sequence. They do not establish optical resolution, performance on other cameras or a safe time to stop capturing.

#### Local alignment at full resolution

With [local alignment enabled](https://github.com/carstenartur/Photographer/pull/496), neither run accepted a whole-frame transformation. Small areas could still be matched to the first exposure in which each showed enough structure.

| RAW frames | Later frames adjusted locally | Matched patches with lower error | Mean absolute error before → after | Reduction |
|---:|---:|---:|---:|---:|
| 65 | 10 of 64 | 13 of 14 | 2.976 → 2.182 | 26.7% |
| 999 | 835 of 998 | 2,083 of 2,115 | 1.753 → 1.525 | 13.0% |

A frame counts once even if several patches moved. The diagnostic compared each accepted grid point's 64 × 64 native pixels with its own local reference before and after registration, prior to fusion. It used integer luma `(54R + 183G + 19B + 128) >> 8` on a 0–255 scale and weighted patches equally. In the 65-frame run one patch worsened. In the longer run 31 worsened and one was unchanged. Blur, exposure and interpolation also affect the error.

The correction can affect very little of the final image. In a separate control, disabling local alignment while keeping the new weighting changed at least one colour channel in 57,960 of 16,017,792 output pixels (0.36%) for the 65-frame stack.

#### Noise and contrast on identical crops

Adaptive produced the lowest brightness variation in the flat area. It also produced the smallest contrast range in the detailed area. Noise can increase both measures, so a larger contrast range alone does not demonstrate better detail.

| Fusion method | Flat area SD, 65 | Flat area SD, 999 | Detail range, 65 | Detail range, 999 |
|---|---:|---:|---:|---:|
| Pixel | 4.133 | 4.975 | 39.35 | 41.55 |
| Regional | 0.969 | 1.290 | 37.72 | 38.14 |
| Adaptive, [#495](https://github.com/carstenartur/Photographer/pull/495) | 1.054 | 1.254 | 37.36 | 37.42 |
| Adaptive, [#496](https://github.com/carstenartur/Photographer/pull/496) | 0.847 | 1.159 | 36.93 | 37.24 |

The columns refer to the number of input frames. Compared with #495, the new Adaptive weighting and alignment reduced the flat area's standard deviation (SD) by **19.6%** for 65 frames and **7.6%** for 999. Detail range is the 95th percentile minus the 5th percentile.

These inputs were cropped **before** fusion. To repeat the measurement, run the [Canon preparation](#reproduce-the-canon-experiment) for each count, then pass the resulting `comparison-*` directory to the [fusion replay](cr3-benchmarking.md#compare-fusion-on-identical-crops). Use the same input directory on both revisions. Measure `ADAPTIVE.png` with luma `0.2126R + 0.7152G + 0.0722B` on 8-bit channels. From the top-left of the 512 × 512 crop, use an 88 × 88 area at (10, 10) for the population standard deviation and a 96 × 96 area at (352, 48) for the percentile range. Percentages use unrounded values.

The crop replay has different alignment evidence from the full frames. Adaptive adjusted zero frames on the short crop series and 12 on the long one. The replay verifies the input hashes and checks that repeated runs produce byte-identical PNGs. The full-resolution patch diagnostic above requires separate measurements during registration.

As a detail check, the [synthetic sweep](#start-with-known-answers) gave Adaptive line contrasts of 0.9285, 0.9222 and 0.9232 at widths of one, two and three pixels. In the incomplete control the missing third group stayed at zero contrast.

#### Full RAW processing time

For 65 originals at 4,956 × 3,232 pixels, the median rose from **15.89 s in #495 to 16.63 s in #496** (+4.7%). The timed runs ranged from 15.28 to 16.79 s and 16.04 to 16.72 s respectively. The ranges overlap.

Each revision ran separately with OpenJDK 25, nine workers, a 3 GiB heap and a 1 GiB processing budget. After one warmup, three calls to [StackFileProcessor](../app/src/main/java/com/photographer/focusstack/analysis/service/StackFileProcessor.java) included RAW development, adaptive fusion and PNG encoding. Repeated outputs were byte-identical within each revision. The 999-frame run also used this Java path. The [HTTP merge endpoints](api.md#analysis) accept 2–100 frames.

#### Buffer reuse and vector gradients

A separate comparison used the same 65 originals and the same replay driver for both revisions. The baseline was [20fb238](https://github.com/carstenartur/Photographer/commit/20fb2383a7fccd13d4072261c180e886bddbf41f). Each row used a fresh OpenJDK 25.0.5 process on Linux x86-64, nine available processors and the vector module enabled. One warmup preceded three measured merges. The default processing budget was 1 GiB for the larger heap and 768 MiB for the smaller heap.

| Maximum heap | Adaptive fusion | Median | Range | Peak process RSS |
|---|---|---:|---:|---:|
| 3 GiB | Before | 17.33 s | 17.25–18.12 s | 3,146 MiB |
| 3 GiB | Reused buffers and SIMD | 14.19 s | 13.97–15.17 s | 1,973 MiB |
| 1 GiB | Before | 18.43 s | 18.01–19.10 s | 1,137 MiB |
| 1 GiB | Reused buffers and SIMD | 14.67 s | 13.77–15.53 s | 1,106 MiB |

At 3 GiB the median decreased by 18.1% and peak resident memory by 37.3%. Running the updated code without the vector module took 15.49 s (15.46–15.70 s). With a 1 GiB heap the median decreased by 20.4% and peak resident memory by just 2.8%. The G1 logs recorded 182 young collection pauses before the change and 16 afterwards at 1 GiB across all four passes. Heap growth and collection timing affect RSS. These measurements cover one subject on one host.

Every run adjusted ten frames and produced the same PNG with SHA-256 `97b155b14d386cfead34f87c345ed3f627935abcb00cca4cc5b7526e2f457caf`.

#### Vector weights and colour accumulation

This comparison starts at [8925848](https://github.com/carstenartur/Photographer/commit/8925848923fd18738b015f047843468d59e78026), which already vectorises colour gradients and reuses RAW decode buffers. Remeasure the baseline in each session. Host load changes the absolute times between panels.

The 65-frame replay ran on Linux with nine available processors on an AMD EPYC 9V74, OpenJDK 25.0.5 and the vector module. Each row used a fresh JVM, one warmup and three measured merges. Both sides used the Java 25 codec and processing classes. Wall time, process CPU time and cumulative Java allocations per merge are medians. RSS is the high-water mark over the whole process including warmup.

| Heap | Adaptive fusion | Wall time (range) | CPU time | Allocated per merge | Peak RSS |
|---|---|---:|---:|---:|---:|
| 3 GiB | Baseline | 13.52 s (13.04–13.56) | 64.05 s | 893 MiB | 2,008 MiB |
| 3 GiB | Vector blend | 10.94 s (10.80–11.03) | 54.98 s | 917 MiB | 1,810 MiB |
| 1 GiB | Baseline | 13.32 s (12.48–13.46) | 65.53 s | 893 MiB | 1,178 MiB |
| 1 GiB | Vector blend | 10.54 s (10.17–12.08) | 50.92 s | 737 MiB | 1,156 MiB |

Median wall time fell by 19.1% and 20.9% respectively. All 16 merges used all 65 RAW files, adjusted ten frames and matched the PNG digest above. On this host the vector blend used four fusion bands. The 1 GiB processing budget allowed six concurrent single-worker decoders. With a 768 MiB budget it used three decoders with two workers each. The last eligible decoder buffer becomes the output raster after fusion.

Extra concurrent decodes cost memory. At 3 GiB the warm merge allocated 24 MiB more despite the lower peak RSS. The first merge in each fork allocated more with the vector blend, from 1,673 to 2,395 MiB at 3 GiB and from 1,824 to 2,008 MiB at 1 GiB. Allocation totals include transient objects that the collector can reclaim during a merge. This is a single scene on one host. The timings do not establish that reducing the heap speeds up other workloads.

#### Registration and packed peak ages

[PR #507](https://github.com/carstenartur/Photographer/pull/507) borrows the moving full-resolution frame during registration and stores eight saturating exposure ages in each short. On the same 65 originals it allocated about **26.7 MiB less per merge**. With four CPUs and a 1 GiB heap it was slower in both paired comparisons. Peak RSS varied in both directions. With a 660 MiB heap the previous version fell back to embedded previews. The new version completed all 65 RAW frames in a median of 25.63 s with the same ten adjustments and PNG digest as the 1 GiB run. [Measurements and individual runs](cr3-results/2026-12-15-windowed-import/README.md#5-adaptive-focus-stack-perf11)

#### Replay a full RAW stack

Use the verified `r5-65.json` plan from the [Canon experiment](#reproduce-the-canon-experiment) with the cache path from the download step. Run each configuration in a fresh JVM. This phase processes complete CR3 files in plan order and ignores the crop, region labels and manual registration parameters.

```bash
CACHE="$HOME/.cache/photographer/focus-r5"
JDK_JAVA_OPTIONS=--add-modules=jdk.incubator.vector \
  mvn -B -pl app -am -Pfocus-pilot -DskipTests -Dfocus.phase=benchmark-raw \
      -Dfocus.heap=3g "-Dfocus.dir=$CACHE/r5-65.json" test
```

For a smaller heap use `-Dfocus.heap=1g`. Omit the module option to test the scalar path. The replay verifies every file digest before warmup, rejects skipped frames and preview fallback, and checks that every pass reproduces the warmup PNG digest and adjustment count. Each run creates a new `full-raw-*/report.json` beside the plan. The median covers only the timed merges, including PNG encoding. On Linux, `processPeakRssBytes` is the high-water mark of the entire fork including warmup, heap, native buffers and thread stacks. On systems without that counter the value is null.

`vectorBlend` records whether the vector kernel is available for complete windows. `warmupCost` and each entry in `trialCosts` give process CPU nanoseconds and total Java bytes allocated across threads. Unavailable counters are null. Compare allocations separately from live heap and process RSS.

### Input contract

Pass an absolute plan filename via `focus.dir` in benchmark mode. The helper uses a fixed 512 × 512 crop at (2420, 1100) and three 96 × 96 regions within that crop. These are exploratory sensor-coordinate measurements. The plan uses identity transforms and supplies no independent labels. Lens breathing, subject drift and camera motion can move the detail relative to a region. Verify registration before interpreting a peak as the location of a particular feature.

For another sequence copy a generated input plan, give it a new `revision` and declare the following before looking at scores.

- Use at least two unique files in acquisition order. Supply `file` relative to the plan or absolute, lowercase `sha256`, and `scale`, `dx`, `dy` per frame. Use CR3 throughout or supported raster files throughout. The [registration convention](focus-pilot.md#registration-and-limits) maps the first image into the current image. Anchor frame zero at (1, 0, 0).
- Set `crop` in developed pixels, then `regions` relative to the crop. Each region needs at least 8 × 8 pixels. The quarter-size gradient needs at least 12 × 12 and otherwise returns zero. Limit the 16-pixel grid to 16,384 cells. Choose an odd `trials` count of at least three.
- Set `labels` to null for exploratory runs. For a separately adjudicated series, use one row per region and one entry per exposure. Values are `SHARP`, `BLURRED` and `INDETERMINATE`. Preserve unresolved judgments. Use independent source review before running comparisons. Optionally supply one `targets` entry per region with relative light and dark rectangles as in the pilot.
- The output contains local paths, crops and ratings. Keep it private. To rerun, use the original input directory or restore it alongside the saved plan. A shortened negative control requires a fresh plan and the corresponding label columns. A shorter sweep alone does not establish that a detail is missing.

## Decisions and measurements

The three tile baselines apply the production ImageJ Laplacian variance threshold of 0.3 to every tile intersecting a region. This is the same rule as the bounded service. A regression test compares both on identical short input. The local path streams frames and retains masks and numerical curves. It never resets accumulated coverage at frame 48.

The other methods work on display luma strictly inside each region. They measure Laplacian standard deviation, mean absolute second differences along both axes (SML), root mean squared Sobel gradient (Tenengrad), or the average of two levels of Haar detail energy. Adaptive SML descends into the strongest quadrant when its mean exceeds 1.25 times the parent mean, with a minimum child size of 16 × 16. Preview experiments use 2 × 2 area means for SML and 4 × 4 means for Tenengrad. These simulate a lower resolution input. Real LiveView sharpening, frame latency and focus repeatability still require hardware measurements.

For each curve the peak must rise above the lowest earlier score by at least 20% of that low and at least 0.25 score units. Two consecutive samples must then fall below 90% of the rise above that low. A higher peak resets the confirmation. Record the first point where every region qualifies. Later observations cannot revise advice. These thresholds are experimental and the score scales differ. The full-stack comparison instead accepts exposures at or above 90% of each final prominent rise and uses Regelsuche `MinimumCover` with 10,000 search nodes. `MINIMUM` certifies the rule only. `SEARCH_LIMIT` is an incumbent and `UNCOVERED` produces no subset.

The fixed four-step and [adaptive](../app/src/main/java/com/photographer/focusstack/camera/strategy/AdaptiveStepStrategy.java) variants read SML scores at visited positions only. Adaptive steps use the regional mean and a base step of four. Both schedules include the final position. A skipped sharp frame cannot satisfy the reference. Advice is a count among the sampled positions. Projected exposure savings compare that count against every input, including skips. The full-sweep solver receives the sampled sequence after replay. Retrospective selection never earns capture savings.

### Reading a comparison

- `plan.json` and `report.json` record ordered inputs, hashes, software, development time, configured heap and Linux process peak resident bytes when available. The process peak includes RAW decoding and native memory. It cannot attribute memory to individual methods.
- `curves.json` contains per-frame values in region order. `methods.json` records sampled indices, regional maxima, first advice, greedy and exact choices. A maximum alone need not qualify. `summary.csv` distinguishes advice count from the last original index visited. A blank saving is unknown. Unlabelled input remains indeterminate.
- `frames/` holds the common developed PNGs. `full.png` is Photographer's streaming colour merger. `pyramid.png` merges three Laplacian bands by strongest absolute luminance coefficient and averages the coarse base. Each distinct prefix or subset maps to a PNG through `outputs`. Identical frame lists share a measurement.
- `missingDetails` lists only regions with exclusively blurred selected inputs. `uncertainDetails` records unknown coverage. Check signed line contrast, regional mean absolute luma differences from the full merge, and the median absolute diagonal response of disjoint 2 × 2 blocks against `source-diagonal.json`. Texture and noise both influence the latter. Inspect the PNGs for halos, seams and double edges. A small difference from the full merge cannot prove optical fidelity.
- Development, registration, hash verification and writing the shared crop cache are timed once. After a warmup, analysis includes reading the cached PNGs, scoring and solving. Simulated sampling is charged for all scores computed offline. Merge trials rotate order and include PNG reads, fusion and encoding. The selected total is the median of paired analysis and selected merge durations. Processing saving subtracts that total from the full merge median. Negative values mean slower processing. This compares work on cached crops and excludes capture, download, RAW preparation and final writes. Use the optical pilot for end-to-end trials with repeated RAW development.

Related methods include [Choi et al. on adaptive image selection](https://cs.uwaterloo.ca/~vanbeek/Publications/focusStacking.pdf) and the [review of shape-from-focus operators](https://doi.org/10.1007/s11831-026-10547-1). The thresholds and synthetic fixtures here are local experiments.
