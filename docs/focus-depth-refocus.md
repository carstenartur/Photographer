# Relative depth and RGB16 refocusing

This local follow-up to #520 targets base commit
`e195c338a9d04b0f5cc0128240cc09446931eedc`. It does not change versions, tags, release
workflows, dependencies or the ongoing 0.1.10 publication. Apply it in a separate
checkout when evaluating it.

## Processing and limits

`FocusPlanes` keeps one RGB16 sharp composite and per-pixel first/second focus scores.
Memory does not grow with the number of frames. It does not retain the complete stack.

The selected default combines multiscale focus estimation, the existing conservative
registration and depth-aware RGB16 rendering. Bilateral depth smoothing is **off by
default**: the public comparison did not show a reliable benefit for its additional
runtime. It remains an explicit option, `focusstack.processing.depth.smoothing=true`,
for scenes where visual inspection supports it. The comparison includes both choices.

| Server property | Default | Reason to change it |
|---|---|---|
| `focusstack.processing.depth.multiscale` | `true` | `false` uses single-scale responses. The unregistered single-scale control has higher mDFF boundary F1 and a focused-gradient ratio closer to one on 9/10 JPEG scenes. Multiscale reduces source-envelope excess and measured JPEG core time; it is a tradeoff, not a quality optimum. |
| `focusstack.processing.depth.smoothing` | `false` | `true` enables the two bilateral passes for a visual comparison on the current scene. |
| `focusstack.processing.depth.registration` | `true` | `false` preserves coordinates for already registered stacks. Automatic corrections can degrade an individual prealigned scene. |

These settings apply consistently to DEPTH, CONFIDENCE and REFOCUS. For the prealigned
public mDFF input, compare with `registration=false`; the replay reports both cases.
To reproduce `SINGLE_SCALE`, set all three properties to `false`.

1. Read rendered sRGB samples at their original precision. RGB8 inputs are promoted by
   multiplication by 257. RGB16 inputs use their raster samples directly, including
   child-raster strides; they never pass through an RGB8 photograph buffer.
2. Use the existing conservative `FocusRegistration` against the first frame. Its
   estimator receives an RGB8 proxy; the resulting scale/translation is applied once
   to the original RGB16 samples using bilinear interpolation. Uncovered pixels supply
   neither colour nor focus evidence. This reuses the established global registration,
   without chaining resampling or introducing a second motion estimator. It does not
   use the RGB8-only local-warp path or solve rotation, parallax or subject motion.
3. Measure modified Laplacians at spacings 1, 2 and 4, normalized by squared spacing,
   with weights 0.65, 0.25 and 0.10. Pool the responses over 3×3, 7×7 and 15×15 windows
   with weights 0.60, 0.30 and 0.10. The integral-image sums use doubles. The comparison
   includes a single-scale 3×3 control and the unchanged original 12×12-cell algorithm.
4. Compute confidence from the original best/runner-up gap. A peak below one normalized
   RGB8 luma level gives zero confidence. When enabled, two radius-three joint colour/
   confidence bilateral passes smooth the relative plane map. Zero-confidence neighbours cannot
   pull a confident estimate towards an arbitrary tied winner. Smoothing never increases
   confidence. It may still transfer colour texture or preserve an erroneous confident
   plane; it is not a posterior uncertainty model.
5. Render a photographic result in RGB16. Gaussian sigma grows by 0.85 pixels per
   relative plane difference, capped at 3.2 pixels and radius eight. Kernels interpolate
   continuously. Accumulation uses linear sRGB light with normalized weights. Pixels
   at least one relative plane apart do not exchange colour. Selected-plane and
   unknown pixels preserve their sharp source samples exactly. Between confidence
   0.1 and 0.5, a cubic smoothstep fades the blur in linear light and weights each
   neighbour's contribution. At or below 0.1 the pixel stays exact; at or above 0.5
   it receives full blur. This avoids an abrupt sharp/blurred switch at the uncertainty
   threshold. It deliberately reduces defocus where the estimate is uncertain;
   it is not additional depth information.

`DEPTH` and `CONFIDENCE` remain RGB8 diagnostic PNGs. `REFOCUS` produces an RGB16 sRGB
PNG, even for an RGB8 source; that output format cannot restore information absent from
the input. Alpha-bearing inputs and unsupported high-precision rasters, including
non-sRGB RGB16, are rejected instead of silently quantized. Lower-precision inputs
use the colour conversion supplied by `BufferedImage.getRGB` before promotion.

The input must be in focus order. Plane differences are not lens distances, dioptres,
or a calibrated circle of confusion. The symmetric surface mask assumes neither near-
to-far nor far-to-near capture. It reduces cross-surface fringes but cannot synthesize
concealed background, foreground spreading or physically accurate bokeh. It can keep
an estimated depth boundary too hard. Wrong depth remains visible in the photograph.

### Memory admission

The estimator reserves `64 × width × height + 2 MiB` for owned live work buffers and
output. `SeriesProcessor` additionally reserves the decoded input, RGB16 RAW development
and optical-correction workspace, and 24 MiB for processing/encoding overhead. This is
an admission estimate, not allocated-byte volume or measured RSS. The original process
budget still controls concurrent work, and an insufficient budget is rejected before
decoding. Higher precision and per-pixel estimates need more memory than the old grid;
large photographs may require a higher configured budget. The maximum remains 32 million
pixels and 2–48 frames. Burst processing is unchanged.

A 5472×3648 RGB16 raster requires about 1.37 GiB of admission capacity
(`72 × pixels + 30 MiB` including the inspected raster), before any
additional RAW16-specific reservation. The unchanged default decode budget is at most
1 GiB, so **20-megapixel refocusing requires explicit configuration**. For a host with
sufficient physical RAM, for example:

```bash
java -Xmx4g -Dfocusstack.processing.decode.max-bytes=2147483648 \
  -jar app/target/focusstack.jar
```

This gives the application a 4 GiB heap and a shared 2 GiB processing budget. It is not
a measured full-resolution throughput claim. The public benchmark images are much
smaller. Raising the heap alone does not raise the default 1 GiB processing cap.

## Reproduce the regression checks

Use JDK 25 and Maven 3.9 or newer. From the repository root:

```bash
mvn -B -pl app -am test \
  -Dtest=FocusPlanesTest,FocusPlanesPrecisionTest,DepthRefocusTest,DepthMetricsTest,BoxRefocusTest,SeriesProcessorTest,SeriesControllerTest,LocalFocusRegistrationTest,AdaptiveFocusFusionTest,StackFileProcessorTest,RawDecodeBudgetTest,BurstAverageTest \
  -Dsurefire.failIfNoSpecifiedTests=false
python3 -m unittest discover -s scripts -p 'test_analyze_focus_planes.py' -v
```

The controls test sub-RGB8 contrast, lower-bit retention through RAW development and
HTTP/PNG round trips, RGB16 subimages, registration and canvas edges, depth boundaries
inside a former cell, zero-confidence neighbours, ties, finite ranges, tiny inputs,
memory admission, constant-colour borders, bright/dark halo leakage and the spread and
linear-light energy of a point, including continuity around the confidence threshold.
Default tests use generated images and existing tiny
fixtures; they do not download data or contact a camera.

In a restricted environment that prevents Mockito's dynamic attachment, start the test
JVM with the already resolved `mockito-core` JAR as a Java agent. For example, set
`JDK_JAVA_OPTIONS=-javaagent:/absolute/path/to/mockito-core-VERSION.jar` for the regression
command. This is a local JVM startup setting, not a repository or release change.

## Reproduce the public comparison

Download the existing, SHA-256-pinned caches first. Their source and attribution are
documented in [focus-public-scenes.md](focus-public-scenes.md).

```bash
DEPTH="$HOME/.cache/photographer/mdff"
SCENES="$HOME/.cache/photographer/focus-scenes"
python3 scripts/fetch_focus_depth.py "$DEPTH"
python3 scripts/fetch_focus_scenes.py "$SCENES" --screen
mvn -B -pl app -am test -Dtest=FocusPlanesReplayTest \
  -Dsurefire.failIfNoSpecifiedTests=false -Djacoco.skip=true \
  "-Dfocus.planes.replay=$DEPTH" "-Dfocus.planes.jpeg=$SCENES"
```

The two test methods print new `planes-mdff-*` and `planes-jpeg-*` output directories.
Run the analyzer once for each printed directory:

```bash
python3 scripts/analyze_focus_planes.py /absolute/path/to/planes-mdff-RUN
python3 scripts/analyze_focus_planes.py /absolute/path/to/planes-jpeg-RUN
```

Each directory contains `run.properties`, per-scene `metrics.csv`, individual
`trials.csv`, PNGs, and—for mDFF—gzipped sampled raw planes, confidence and reference
depth. The analyzer writes scene-level summaries, paired differences, held-out lookup
tables and a Markdown summary in `analysis/`. Inputs are rechecked against all pinned
hashes. The PNG comparisons and inputs remain outside the repository. Set
`-Dfocus.planes.images=false` to omit the PNGs, or both `-Dfocus.planes.sceneLimit=1`
and `-Dfocus.planes.trials=1` for a smoke run; such a run is not the final comparison.

### Comparators and timing

| Variant | Plane estimate | Refocus | Registration |
|---|---|---|---|
| `LEGACY_12_BOX` | Original 12×12 cells, original confidence floor | Original RGB8 box blur | None |
| `SINGLE_SCALE` | Per-pixel 3×3 support | RGB16 depth-aware Gaussian | None |
| `MULTISCALE` | Multiple derivative/support scales | RGB16 depth-aware Gaussian | None |
| `EDGE_AWARE_BOX_RGB16` | Multiscale plus bilateral depth smoothing | Original square gather in encoded sRGB, retaining RGB16 | None |
| `EDGE_AWARE` | Same smoothed estimates | RGB16 depth-aware Gaussian | None |
| `REGISTERED` | Multiscale with optional smoothing enabled | RGB16 depth-aware Gaussian | Existing conservative registration |
| `REGISTERED_MULTISCALE` | Multiscale, without optional smoothing; selected default | RGB16 depth-aware Gaussian | Existing conservative registration |

The two edge-aware renderer variants must have identical sharp images and depth/
confidence data. This separates rendering effects from depth-estimator changes. The
renderers differ in kernel shape, linear-light accumulation, surface support and
confidence transition; the comparison does not isolate only the surface mask.

Every scene/variant receives one warmup, then three measured trials in rotating order.
The total covers construction, adding all decoded frames, finalizing/extracting depth
and confidence, and rendering the middle relative plane. Smoothing belongs to the
estimation phase. Source decoding, metric calculation, hashing and PNG encoding are
outside the interval. Hashes of repeated rendered pixels must agree. Each scene is
summarized by its median trial; aggregate tables use the median of scene values, not
millions of pixels as independent observations. Runtime remains host-dependent.

### What the depth numbers mean

The 21 mDFF test scenes have ten 552×309 images and reference depth in metres. The
arrays named `disp_test` are Z depth, not disparity: the authors' projection and
packing code apply reciprocal scale factors. Their packing code uses unsorted
directory enumeration and stores no focal-distance vector. A linear conversion from
array index to metres is therefore unsupported. The RGB float arrays contain rendered
8-bit values; the authors explicitly convert BGR to RGB before packing.

The diagnostic uses finite reference depths in the range 0.1–4 m and removes a four-
pixel outer border. Relative estimates before confidence masking are evaluated on common
reference support, including low-confidence pixels and smoothed fractional estimates;
confidence coverage and conditional error are reported
separately. The following measurements answer different questions:

- **Depth-boundary precision, recall and F1:** compare changes in rounded plane labels
  against reference-depth jumps exceeding both 0.1 m and 10% of nearer depth, allowing
  a three-pixel localization tolerance. This tests segmentation boundaries without
  assuming any ordering of integer plane labels. Smoothing fractional labels is still
  an assumption about the supplied focus order.
- **Leave-one-scene-out categorical MAE/RMSE:** sample every fourth pixel. For each held-
  out scene, fit the mean reference depth of each rounded label only on the other
  20 scenes. Missing labels use the training-only mean. Score the held-out scene and
  compare with that same training-only constant-depth baseline. This is a diagnostic
  of predictive information in labels, not optical lens calibration. Ground truth
  never enters `FocusPlanes`, input ordering or image rendering.
- **Signed Spearman:** retain the sign of the raw index/depth association. Do not select
  a favourable direction separately for each scene. With unverified storage order,
  it is descriptive, not an absolute depth-quality score.

These are development data once used to make implementation decisions. The ten
`learn2refocus` JPEG scenes have no calibrated depth truth and are not included in
metre-based accuracy figures.

### Halos and retained detail

The public image metrics include RMS Sobel ratios in fixed 32-pixel cells relative to
the best input, ratios on cells where the selected source reaches 95% of that maximum,
and source-reference/envelope differences within reference-depth boundary bands.
Ratios above one can reflect noise, overshoot or doubled edges. A lower image error
can mean too little blur. These are diagnostics, not optical quality labels or a
certificate of halo absence.

Where registration changes the canvas coordinates, source-image comparison metrics
are omitted rather than comparing registered output to unwarped references. The depth
reference stays on the first frame's canvas. Controlled RGB16 two-surface and impulse
tests supply a separate, exact check of cross-surface contamination and blur behavior.

### Measure process memory separately

Allocation volume is not peak memory. A test-only standalone probe reads and verifies
one mDFF stack and retains the ten input frames, accumulator and result while reporting
allocation and heap-pool measurements:

```bash
java -Xms64m -Xmx512m -Djava.awt.headless=true \
  -cp app/target/classes:app/target/test-classes \
  com.photographer.focusstack.analysis.service.FocusPlanesMemoryProbe \
  "$DEPTH" registered-multiscale 0
```

Repeat with `legacy`, `multiscale`, `edge` and `registered` (with optional smoothing),
each in a fresh JVM. On Linux, wrap the
command with `/usr/bin/time -v` to obtain peak RSS. If that executable is absent,
`resource.getrusage(resource.RUSAGE_CHILDREN).ru_maxrss` in a fresh Python parent reports
the child's peak RSS in KiB. Do not label the sum of heap-pool peaks as simultaneous
heap usage or process RSS. The probe's core interval is cold and must not replace the
warmed timing comparison above.

<!-- measured-results:start -->
## Measured results on 16 December 2026

The final run used Java 25.0.5.1, Linux amd64, nine visible processors and a 512 MiB
heap, without instrumentation. It covered all 21 mDFF and ten JPEG scenes, 300 input
photographs, seven variants, one warmup and three measured trials per scene/variant
(651 measured jobs). Input and repeated-output hashes were checked. These are
host-dependent development results, not full-resolution camera throughput.

| Variant | F1 | LOSO MAE (m) | Known (%) | Core (ms) | Render (ms) |
|---|---:|---:|---:|---:|---:|
| LEGACY_12_BOX | 0.153 | 0.603 | 56.6 | 35.2 | 10.6 |
| SINGLE_SCALE | 0.239 | 0.616 | 68.0 | 208.0 | 176.8 |
| MULTISCALE | 0.222 | 0.617 | 65.2 | 218.2 | 168.1 |
| EDGE_AWARE_BOX_RGB16 | 0.204 | 0.616 | 65.2 | 145.4 | 23.8 |
| EDGE_AWARE | 0.204 | 0.616 | 65.2 | 283.9 | 162.0 |
| REGISTERED | 0.239 | 0.639 | 63.1 | 326.0 | 148.0 |
| REGISTERED_MULTISCALE | 0.255 | 0.629 | 63.1 | 269.1 | 152.2 |

The selected default has a higher boundary F1 in 20/21 scenes
than legacy. Its categorical LOSO MAE is worse in 13/21 scenes.
This **does not demonstrate improved metric depth**. Median boundary precision is
0.148, compared with
0.155 for legacy; increased boundary recall
is not equivalent to accurate segmentation. The constant training-mean baseline has
median MAE 0.610 m. Compare per-scene differences;
subtracting separate medians can give a misleading ranking.

Optional smoothing is disabled because it does not reliably improve depth quality.
Multiscale has lower boundary F1 than the single-scale control in 18/21 mDFF scenes,
but less boundary-envelope excess in all 21. On JPEG, its paired median core time is
51.9 ms lower, although its focused-gradient ratio is farther from one in 9/10 scenes.
Its estimation phase is slower; the lower total time comes from rendering. These
diagnostics support an explicit choice of settings, not a claim of superior detail.
In the registered pair, omitting smoothing saves a paired median 23.1% on mDFF and
31.3% on JPEG. Registration remains useful for capture displacement but can
harm prealigned data: in mdff15, one adjustment reduces F1 from
0.232 to
0.124, and known coverage
from 89.5% to
69.4%.
Use the documented registration-off setting for such comparisons.

| Variant | JPEG core (ms) | JPEG focused gradient ratio | mDFF boundary-envelope excess |
|---|---:|---:|---:|
| LEGACY_12_BOX | 106.0 | 0.983 | 1.667 |
| SINGLE_SCALE | 424.0 | 0.999 | 0.325 |
| MULTISCALE | 380.2 | 1.006 | 0.218 |
| EDGE_AWARE_BOX_RGB16 | 415.8 | 0.959 | 1.295 |
| EDGE_AWARE | 592.7 | 1.007 | 0.218 |

These image quantities are proxies. A ratio above one can include artifacts; less
source error or more gradient can result from less applied blur. The final confidence
transition was introduced after visual review of mdff0 found a sharp/blurred mottling
at the former hard threshold. It makes the effect continuous, at the explicit cost of
weaker blur in uncertain areas. Residual selection texture and incorrect depth remain.
The high-confidence impulse/halo controls still exercise the full blur.

Registered source-image comparisons are available on only 13/21 mDFF scenes and 2/10
JPEG scenes. Their aggregate values are not compared to all-scene source medians.
The default's JPEG median core time is 462.6 ms.
The paired median slowdown versus legacy is 7.28× on mDFF and
4.35× on JPEG. Higher precision and per-pixel processing have a real cost.

| Variant | Peak process RSS (MiB) | Analytical buffers (MiB) | Allocated volume (MiB) |
|---|---:|---:|---:|
| LEGACY_12_BOX | 71.0 | 1.97 | 9.13 |
| MULTISCALE | 82.8 | 12.41 | 35.48 |
| EDGE_AWARE | 82.7 | 12.41 | 36.78 |
| REGISTERED | 89.5 | 12.41 | 43.91 |
| REGISTERED_MULTISCALE | 88.3 | 12.41 | 42.61 |

RSS is the median of three fresh JVMs per variant on mDFF stack0, with ten decoded
inputs retained, -Xms64m and -Xmx512m; Linux wait4 records whole-process peak RSS.
The other columns are distinct measurements/estimates and must not be added together.
The public inputs are small; the full-resolution admission requirement above still applies.

The final regression run passed 79 Maven tests, and five Python analyzer controls
passed. The two optional public replay test methods also passed. Per-scene values are
saved as [mDFF CSV](../examples/focus-pilot/depth-refocus-mdff.csv),
[JPEG CSV](../examples/focus-pilot/depth-refocus-jpeg.csv) and
[process RSS CSV](../examples/focus-pilot/depth-refocus-rss.csv).
<!-- measured-results:end -->

## Sources

- Hazirbas, Soyer, Staab, Leal-Taixé and Cremers, [Deep Depth From Focus](https://arxiv.org/abs/1704.01085), ACCV 2018.
- [mDFF dataset and license](https://github.com/MaximilianStaab/mDFF): data CC BY 4.0; no toolbox code is incorporated.
- Author [projection](https://github.com/MaximilianStaab/mDFF/blob/master/python/project_pointclouds.py) and [HDF5 packing](https://github.com/MaximilianStaab/mDFF/blob/master/python/pack_to_h5.py) establish depth units, RGB conversion and the storage-order limitation.
- Tedla, Zhang, Zhang and Xin, [Learning to Refocus with Video Diffusion Models](https://learn2refocus.github.io/), SIGGRAPH Asia 2025; only the existing pinned original-JPEG sample is used.
- [Guided Image Filtering](https://people.csail.mit.edu/kaiming/eccv10/index.html) discusses edge-preserving guidance and texture transfer. The present implementation uses the explicitly described bilateral filter, not that implementation.

## Calibrated axial distance

Use FocusPlanes.metricDepth before encoding the preview. For each one-based
focus step measure a planar target's axial distance in metres from the optical
centre. Bind profile to camera, lens, zoom, aperture and exact sweep. Use
independent intermediate distances to bound interpolation and calibration
error in metres and repeated sweeps to bound planeError in steps. Confidence
only gates validity. Bounds are conditional on these empirical errors.
MetricDepth.convert linearly interpolates the measured sequence and masks
uncertain edges with NaN. Map.project needs undistorted pixel coordinates
and intrinsics in pixels on the registered canvas. Three double maps cost
24 bytes per pixel in addition to inputs. The synthetic test checks arithmetic,
not real-world camera accuracy. Relative previews remain the default.

On **Image series → Calibrated depth** supply the calibration JSON and a captureProfile
identifier independently checked against the actual sweep. Profile names are user
assertions. No camera metadata validation is implied. The optional application/json
multipart part named metric uses mode DEPTH and returns gzip-compressed CSV with
zero-based x,y and axial z_m,lower_m,upper_m. Each invalid sample remains NaN.
The numbers shown in the placeholder are illustrative only.

### Low-contrast stress test

After compiling the tests, run from the project root on Java 25 with
`java -cp app/target/classes:app/target/test-classes com.photographer.focusstack.analysis.service.DepthProbe`.
Eight seeded scenes each contain three random grayscale patches (levels 118–137)
at 1.0, 1.2 and 1.4 m. Five frames use a disk blur radius equal to the focus step
offset and independent Gaussian noise before rounding. The default focus estimator
uses the inner regions for evaluation, excluding 8 pixels at patch boundaries.
The assumed errors are 0.25 steps and 0.01 m. Each row has 129,024 eligible pixels.

| Noise σ (8-bit levels) | Valid pixels | Mean absolute error on valid pixels | Truth inside interval on valid pixels |
|---:|---:|---:|---:|
| 0 | 129024 | 0 mm | 100% |
| 2 | 128937 | 0 mm | 100% |
| 5 | 92944 | 9.42 mm | 96.11% |
| 10 | 45978 | 90.58 mm | 65.17% |

Targets coincide with the calibration planes. This tests focus selection under noise,
not interpolation accuracy, real optics or calibrated probability coverage. Wrong
focus peaks can pass the mask. Verify errors on independent scenes at the actual
noise and texture levels before using these bounds for measurement.
