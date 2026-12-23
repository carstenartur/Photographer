# CR3 benchmark methodology

## Fresh sRGB16 performance criterion

Use [the paired workflow](../.github/workflows/cr3-srgb16.yml) to assess the 20% target.
A green workflow confirms the measurements and checks ran. Read the separate
verdict in the job summary and `fresh-srgb16/summary.json` before making a speed claim.

On Linux with JDK 25, Maven, GCC and libraw-dev, run from the repository root

```sh
python3 scripts/benchmarks/test_compare_srgb16.py
mvn -B -ntp -Pbenchmarks -pl canon-cr3-benchmark -am -DskipTests package
mvn -B -ntp -f cr3-browser/pom.xml package
mkdir -p target
gcc -O2 -std=c11 scripts/benchmarks/libraw_bench.c -lraw_r -lstdc++ -fopenmp -o target/libraw-bench
PATH="$PWD/cr3-browser/target/node:$PATH" python3 scripts/benchmarks/compare_srgb16.py \
  canon-cr3-benchmark/target/benchmarks.jar target/libraw-bench
```

Each of three fixed captures runs through five rotations on the same host.
The start position moves by one engine per rotation. Every round starts a new process per
engine, warms it with five imports and measures seven more. Each Java entry
point gets five independent JMH forks per file, one per rotation, in single-shot
mode with a single import per iteration. JMH measures `ImageIO.read(File)` and
`decodeCameraSrgb16(null, 0)` as well as `Cr3ColorImporter.open(path)` through the completed ImageJ composite, excluding window display. The JVM uses four visible processors and
`-Xms64m -Xmx1g`. Node uses four workers with either an ArrayBuffer or a file.
The reference is LibRaw with camera white balance, quality 0 and sRGB16.
The pipelines can differ in crop, optics, tone and demosaicing. The trial
requires identical dimensions and full-frame fingerprints for ImageIO, direct
Java, the three ImageJ planes and both npm entry points on these upright, profiled fixtures. LibRaw
has its own fingerprint. Java fingerprints are collected in separate preflight processes.
No destination is supplied, no GC is requested and each call reopens the file.

The workflow repeats the comparison with `--compact --output target/srgb16/compact`.
This second profile uses `-Xms64m -Xmx224m` and sets `MALLOC_MMAP_THRESHOLD_=131072`
for all processes on glibc. The heap budget covers one fresh result for these
fixtures. Larger photos or applications retaining images need extra headroom.
A third run uses `--g1 --output target/srgb16/g1` with a 256 MiB initial heap,
a 1 GiB limit and fixed 80% initiating heap occupancy. It retains the glibc
threshold from the compact run. Report all three profiles separately.
See [results and limitations](cr3/srgb16-results.md). See the [JMH module](../canon-cr3-benchmark/README.md#fresh-srgb16-imports)
for a separate Linux hardware counter run.

Divide each process median time and peak RSS by the corresponding LibRaw
measurement in its round. Every time ratio must be at most 0.80 and every
RSS ratio strictly below 1.00. Report misses even if the median passes.
Repeat on independent hosts before generalising. Raw results and versions
are in `target/srgb16`. Keep the older probe, strip and reuse comparisons
separate for diagnosis.

- `pixel_bytes` is the payload of the returned image (width × height × 6).
- `allocated_b` is JMH GC profiler allocation per operation.
- `heap_used_b` is maximum sampled Java heap occupancy after iterations.
  It can include unreachable arrays awaiting collection.
- `rss_kib` is peak resident process memory including warmup, runtime and workers.
  Java reads Linux VmHWM inside the measured fork. The live object graph cannot
  be inferred from these counters.


CR3 pull-request performance checks compare the base and head revisions on the same host. Longitudinal `main` history remains useful for trends and component localisation, but it is not used as the causal pull-request baseline.

## Optical scheduling and CRX detail rows on 2026-12-15

The [complete import comparison](cr3-results/2026-12-15-balanced-import/README.md) times the full-plane, fixed-strip and dynamically scheduled readers alongside LibRaw 0.22.3. It includes a [paired stage probe](cr3-results/2026-12-15-balanced-import/README.md#reproduction), reverse-order measurements and separate results for complete Bayer reads.

## Optical windows, adaptive expansion and focus stacks on 2026-12-15

The [windowed import measurements](cr3-results/2026-12-15-windowed-import/README.md) compare the packaged Java reader with `fc16df7` and LibRaw 0.22.3. They include individual process results, native mosaic and RGB16 byte comparisons, sampled output, full development with limited heap, isolated adaptive quantization and a 65-RAW merge.

## Profiled RGB16 and Bayer imports compared with LibRaw on 2026-12-15

The [four-file comparison with LibRaw 0.22.3](cr3-results/2026-12-15-profiled-import/README.md) measures the standard Java 25 ImageIO path and caller-owned native mosaics. It reports wall time, process CPU, peak RSS and Java allocation separately. The report includes a follow-up on the R5 Mark II, Java 21 checks, isolated adaptive quantization and fingerprints for 13 originals.

## RGB16 and Bayer imports compared with LibRaw on 2026-11-24

The [six-file RGB16 comparison](cr3/import-comparison-2026-11-24/README.md) measures the default `ImageIO.read(File)` path at `6cb25a7` against LibRaw 0.21.4. It includes an independent comparison of byte-identical Bayer output on three originals, peak process memory, individual observations and instructions for reproducing the runs.

Subsequent decoder measurements cover [lossless RAW prediction](cr3/lossless-rice-width-2026-11-24.md) and [C-RAW detail coefficients](cr3/detail-entropy-2026-11-24/README.md). The [color-chart procedure](cr3/color-chart-validation.md) measures developed RGB16 values against physical reference patches under a specified light.

The [entropy replay after adaptive fusion](cr3-results/2026-12-15-entropy-replay/README.md) compares five C-RAW changes and a lossless prediction variant in both run orders. It includes isolated patches, checksums and a default RGB16 import check.

## RGB16 series, destinations and portrait development

The [RGB16 series measurements](cr3/rgb16-destination-performance.md) compare ordinary supplied destinations, caller-authorized workspace reuse, and full-resolution portrait and landscape imports on the public ImageIO API. They also record the file-read counts for metadata parsing.

## Whole-row detail decoding

The [detail-row comparison](cr3-results/2026-12-15-detail-rows/README.md) isolates the CRX row reader, checks every coefficient and bit position, and compares the same change through ImageIO and a complete focus stack.

## RGB16 rotation, source subsampling and metadata reads

The [RGB16 import study](cr3/rgb16-import-2026-11-24.md) compares compact portrait rotation, coarse source subsampling, and a series of six distinct ordinary `ImageIO.read(File)` calls. It records full-output equivalence, memory use, wall time and the number of file reads attributable to TIFF metadata changes.

## Comparison with LibRaw 0.22.2 and 0.22.3 on 2026-11-22

The [release comparison](cr3/import-comparison-2026-11-22/README.md) measures
Photographer 0.1.8 on Java 21 through its public ImageIO entry points. It includes
byte-exact native Bayer comparisons, complete RGB8 and RGB16 imports, process
high-water memory and pinned prebuilt LibRaw versions.

The [RGB16 interpolation experiment](cr3/rgb16-pairs-2026-11-22.md) reports
the exact-output Bayer-pair production change. The [file access and C-RAW
experiments](cr3/io-benchmark-2026-11-22.md) record the other measured variants.

## Complete-import QA and comparison on 2026-11-19

The [four-file QA and performance report](cr3/performance-2026-11-19/README.md)
compares the pixel-preserving RGB16 optimization with its baseline, LibRaw
0.21.4 and DNGLab 0.8.0. It retains full `ImageIO.read(File)` RGB8 controls,
native and RGB16 paths, Java 21/G1 sensitivity, first-import and serialized CLI
boundaries, allocation/RSS evidence, exact input/output hashes and all repeated
observations. The later inclusive-IAD1 crop correction is identified separately
because it intentionally changes developed dimensions and boundary pixels.

[Public Java/C probes](../scripts/benchmarks/README.md) and
[source-based reproduction](cr3/performance-2026-11-19/comparison-setup.md)
make the complete-file study reproducible alongside the JMH regression gates.

The subsequent [adaptive-memory and ImageIO-copy study](cr3/memory-2026-11-19/README.md)
uses the corrected crop as its baseline. It checks automatic low-heap imports,
full numeric equivalence, compact-rotation trade-offs, and compatible-destination
copy elimination. Rejected scheduling and arithmetic experiments remain in its
evidence. Its timing tables are separate from the earlier external-engine study.

## Full RAW focus stacks

The Photographer benchmark measures a stack from opening the originals through writing the PNG. The CPU series in the history develops three copies of the repository's EOS R fixture. To measure a captured stack, pass a directory of CR3 originals whose filenames sort in acquisition order.

```bash
mvn -pl app -am -Pfocus-stack-benchmark -DskipTests test
```

To compare the CPU and TornadoVM paths on the same machine and series, use JDK 25 and an OpenCL GPU with double-precision support.

```bash
mvn -pl app -am -Pfocus-stack-benchmark,focus-stack-gpu -DskipTests \
  -Dfocus.stack.series=/absolute/path/to/cr3-series \
  test
```

Results are saved in `app/target/focus-stack-jmh.json`. The optional `focus.stack.device` property selects a TornadoVM backend and device by index, for example `0:1`. Tune the fork heap with `focus.stack.heap` and the shared decode budget in bytes with `focus.stack.maxBytes`. The GPU keeps the developed frame, focus scores and winning pixels in device memory. Its native buffers need about 18 bytes per pixel on the host and device, plus the Java decode and PNG buffers on the host. CPU prefetch overlaps GPU work when the decode budget allows a second frame. During benchmark setup the GPU run verifies every pixel of the resulting stack against the CPU result.

### Compare fusion on identical crops

To isolate colour fusion from RAW development, point the optional replay at a local comparison directory. It expects `frames/000000.png`, `frames/000001.png`, … in capture order and a `report.json` with a `cropSha256` array of their lowercase SHA-256 digests in that order. Use equally sized, aligned crops and keep the original files outside the checkout.

```bash
mvn -B -pl app -am -Dtest=FocusFusionReplayTest -Dsurefire.failIfNoSpecifiedTests=false \
  -Dfocus.fusion.replay=/absolute/path/to/comparison-directory test
```

The test verifies the input hashes, warms up each method once and alternates their order for three measured trials. It checks repeatability within each method. Find `PIXEL.png`, `REGIONAL.png`, `ADAPTIVE.png` and `timings.csv` in the printed `app/target/fusion-*` directory. Times include reading the cached PNGs, fusion and writing the result. Compare medians on the same host. Compare the images with independently sharp source crops as reduced noise can coincide with lost detail.

Regional fusion measures luminance differences one and three pixels apart, horizontally and vertically. Each pair of parallel differences contributes the square of the smaller absolute difference. In a clipped 10 × 10 neighbourhood of edge positions, the sum plus 256 raised to the eighth power weights all three colour channels of the centre pixel. The offset gives flat frames positive weights. These are experimental settings for aligned 8-bit RGB inputs.

### Adaptive fusion and registration

See the [Gallery walkthrough](web-interface.md#merge-a-focus-stack) for the mode selector and comparison view. The [Canon sweep results](focus-benchmark.md#adaptive-fusion-on-the-canon-sweep) separate full-resolution alignment, crop noise and contrast, and end-to-end processing time.

`ADAPTIVE` uses the first readable exposure as its coordinate system. It searches for translation and uniform scale on box-filtered luminance levels, refines both a wide and a near-centre estimate down to 1/32 pixel steps and checks the fit on a denser grid. A match needs better intensity and edge agreement. The search is limited to ±7.5% translation per axis and ±20% scale. An ambiguous fit, a textureless reference or an image smaller than 32 pixels on either axis can prevent global alignment. Outside the overlap only valid exposures contribute.

When there is no global transform and both dimensions reach 128 pixels, the local fallback uses a grid spaced 64 pixels apart. Each interior point stores the first sufficiently textured 16 × 16 high-pass patch in the original coordinates. This lets a feature first seen halfway through a sweep become its own reference. Frames with a global transform bypass this step.

The local search tests translations within ±12 native pixels per axis on a half-resolution luminance image. It rejects weak matches, competing peaks, negligible gains and peaks at the search boundary. A quadratic fit refines accepted offsets. Bilinear interpolation between grid points brings the displacement back to zero at unmatched nodes and the border. The output samples the original RGB frame once. Neither corrections nor resampling accumulate across frames.

For each pixel the fusion combines two measurements of supported gradients, normalised for the available window area.

- The broad measurement averages one- and three-pixel gradients over 10 × 10 edge positions. The local measurement averages the two weaker responses of the central 2 × 2 cells. Strong local structure shifts weight towards the small window. The local response limits contamination from a strong feature on just one side of a depth boundary.
- The largest channel difference can supply evidence when the luminance difference is small. A robust noise estimate from diagonal differences reduces the influence of noisier exposures. With independent Gaussian noise, the four supported gradient terms in the broad window have an expected sum of `8 × (1 − 2/π) ≈ 2.91` noise variances. The blend adds a common weight based on this estimate so small random fluctuations have less influence. Correlated camera noise and demosaicing can change the actual distribution.
- A running maximum and a one-byte age counter track the dominant focus plane per pixel. After a strong response, a new exposure more than two positions away must beat that maximum to start a new blend. Close exposures and weak responses are blended with positive eighth-power weights. Keep the frames in their original sweep order. The counter saturates at three exposures and stays bounded on long sweeps.

Full-resolution processing shares the decoder worker budget. Parallel bands read overlapping source rows and write separate result rows. The crop replay runs the accumulator on one thread. A crop can have different alignment or noise evidence from the whole image. Do not compare its timing directly with full RAW development.

Each decoder slot can reuse its previous unrotated CR3 image once all bands finish reading it. This applies to all three CPU methods. There is no frame cache. Adaptive reads a dense sRGB integer raster directly and allocates a conversion buffer only for other layouts. The admission budget still reserves room for this conversion. It limits work admitted across requests, while the Java heap and the resident memory of the process also include other allocations.

On Java 25 the optional `jdk.incubator.vector` module accelerates the one- and three-pixel colour gradients. With 256- or 512-bit preferred integer vectors it also evaluates focus strength, peak selection, weights and RGB sums in complete windows. Both paths preserve the scalar order of floating-point operations. Narrower species, clipped edges and partial vectors use scalar blending. The complete scalar implementation runs when the module is absent. Maven Spring Boot and Docker already enable the module.

The RAW pipeline reserves more workers for decoding when vector blending is available. It limits prefetch to the granted memory and reuses the final owned dense RGB raster when eligible. See the [65-frame comparison](focus-benchmark.md#vector-weights-and-colour-accumulation) and [full RAW replay](focus-benchmark.md#replay-a-full-raw-stack) to check timing, allocations, resident memory and output digest on your machine.

### Reproduce the registration check

Place only the input JPEGs of **one** sequence in an external directory in lexicographic capture order. Exclude any expected output. Run once per directory.

```bash
mvn -B -pl app -am -Dtest=FocusRegistrationReplayTest -Dsurefire.failIfNoSpecifiedTests=false \
  -Dfocus.registration.replay=/absolute/path/to/one-jpeg-sequence test
```

The test reports each global mapping or local fallback and the mean absolute luma difference to the first exposure. This whole-frame residual can miss changes in small areas and cannot validate a local feature absent from the first frame. It samples every third row and column over the same valid overlap before and after the mapping, then averages equally across frame pairs. The luma scale is 0–255.

| Input sequence | Adjusted after reference | Before | After |
|---|---:|---:|---:|
| [Six steps](https://github.com/cmcguinness/focusstack/tree/4159421da9503b6a75de1cc4003e6b9ebd3e5ee8/Input) | 5/5 | 5.52 | 2.67 |
| [PCB](https://github.com/PetteriAimonen/focus-stack/tree/0cd289e224fe24aead5b146faeaa46950775f346/examples/pcb) excluding `expected.jpg` | 6/6 | 21.94 | 17.41 |
| [Depth map](https://github.com/PetteriAimonen/focus-stack/tree/0cd289e224fe24aead5b146faeaa46950775f346/examples/depthmap) | 9/9 | 29.86 | 10.31 |

These exploratory examples helped tune the fit. Changes in blur, interpolation and exposure also affect the residual. Lower values alone cannot establish sharper fusion or justify stopping capture. The synthetic controls in `AdaptiveFocusFusionTest` check known transformations, detail across a depth boundary, equal-luminance colour patterns and pixel agreement across band boundaries. `LocalFocusRegistrationTest` checks opposing shifts after a blank first frame, repeated patterns, search limits, fixed borders, drift and parallel bands.

## Local two-ref comparison

The same orchestration used by the pull-request workflow is available from any full Git checkout:

```bash
python3 scripts/run_jmh_compare_refs.py \
  main \
  feature/my-change \
  --output-dir target/jmh-ref-comparison \
  --fail-on-regression
```

Requirements:

- Git with both revisions available locally;
- JDK 25;
- Maven;
- the checked-in CR3 sample fixtures.

The script does not modify the current checkout. It resolves both refs to immutable commit SHAs, creates a temporary detached worktree for one revision at a time, builds the benchmark reactor and executes the same CR3 sentinel set on the same machine.

Generated outputs:

- `base.json` and `head.json`: raw JMH results;
- `comparison.json`: machine-readable classification;
- `comparison.md`: human-readable comparison;
- `environment.txt`: refs, SHAs, order, CPU, platform, Java and Maven details.

Use `--order head-base` for a diagnostic reverse-order run when warm-cache, thermal or host-load drift is suspected. A result should not be treated as causal when reversing the order changes the conclusion.

## Regression rule

The comparator assumes average-time benchmarks, where lower is better. A pull request fails only when:

1. the head/base score ratio exceeds the configured threshold (15% by default);
2. both JMH results provide confidence information; and
3. the head confidence interval is entirely above the base interval.

A large point estimate with missing or overlapping confidence data is reported as `NOISY_WARNING`, not as a confirmed regression.

Each benchmark/parameter pair is classified independently. Results are never averaged into one project-wide number that could conceal a single regression.

## Sentinel scope

Pull requests measure parsing, metadata, preview extraction, complete lossless decoding and the full default RGB16 import through `ImageIO.read(File)`. They compile the complete benchmark module, but do not execute every expensive component and import benchmark for both revisions.

The default pull-request command currently uses one fork to control hosted-runner cost. The raw JSON and environment artifacts are retained so suspicious changes can be repeated locally with additional JMH arguments, for example:

```bash
python3 scripts/run_jmh_compare_refs.py \
  main feature/my-change \
  --forks 3 \
  --order head-base
```

Use `--forks` for the JVM count. JMH 1.37 rejects repeated `-f` options.
Use `--jmh-arg` for additional options such as a profiler. Record both
execution orders when investigating a noisy signal.

## Unchanged-code calibration

Run `python3 scripts/calibrate_cr3_sentinels.py` from a clean checkout.
It builds once and measures the five PR sentinels on the same revision in
both execution orders at one, two and three forks. Each case includes raw
JMH JSON, per-tuple verdicts and environment information. Elapsed build
and measurement times are recorded separately in `target/jmh-calibration`.
On GitHub the **Calibrate unchanged CR3 sentinels** job runs when its driver
changes or when selected in the manual benchmark workflow. The downloadable
`cr3-jmh-calibration` artifact contains the measurements.

[Calibration measurements and gate policy](cr3/benchmark-calibration-2026-11-15.md)


## Longitudinal full-suite scope

Relevant pushes to `main`, the weekly schedule and manual workflow runs execute the complete suite and publish one historical series for every benchmark/parameter pair. The full suite includes:

- container parsing, metadata and preview extraction;
- complete lossless CRX decoding and RAW-linear/RAW-processed pipelines;
- CRX header, plane decoding, MED prediction, tile copying, plane interleaving and per-symbol entropy/adaptation stages;
- black-level, white-balance, demosaic, colour-matrix and sRGB stages;
- end-to-end ImageIO preview, full-sensor and processed-RAW imports, plus Bayer and RGB regions. `importDefaultRgb16ViaImageIo` measures full 16-bit sRGB development through `ImageIO.read(File)`. Earlier `importDefaultRawViaImageIo` measurements used RGB8. The full suite also measures `importCameraSrgb16Direct` with a fresh decoder and output on each invocation.

Use the hierarchy to localise a change. For example, a slower ImageIO import with stable direct decoder and processing-stage series points toward import/integration overhead. A slower processed-RAW total accompanied by a stable entropy decoder but slower demosaic series points toward the processing layer.

The [GitHub Pages history](https://carstenartur.github.io/Photographer/dev/bench/) is an observational time series. Hosted-runner hardware, image, kernel or JVM changes can move all series at once. Every full-suite run stores environment metadata alongside raw JMH JSON. Check that metadata when several series move at the same time.

## LibRaw comparison on 2026-11-16

Photographer at `4a816c8` and LibRaw 0.21.4 returned identical unsigned Bayer values for three 64 × 64 rectangles from the same 6888 × 4546 EOS R RAW file. The file SHA-256 was `89bd55532b0cceb5efa360e97827ba35c2076bce0de4675f3a4413a883dac880`.

Photographer used ImageIO `rawSensor()` with `setSourceRegion`. LibRaw used `libraw_open_file`, `libraw_unpack`, then copied the requested rectangle from the full Bayer buffer using the reported row pitch. Each timed call included opening and closing the file. Pixel comparisons ran outside the timed calls. Both processes used one logical CPU on an AMD EPYC 9V74, a warm file cache, six warmups and nine alternating timed pairs per rectangle. Java used OpenJDK 21.0.13.

| Sensor origin | Photographer median | LibRaw median | LibRaw / Photographer |
| --- | ---: | ---: | ---: |
| (32, 32) | 41.6 ms | 881.4 ms | 21.2× |
| (512, 128) | 34.8 ms | 633.5 ms | 18.2× |
| (6792, 4450) | 554.4 ms | 638.0 ms | 1.15× |

The rows report wall-clock time and the ratio of medians for each position. The decoder needs a longer tile-plane prefix for the rectangle near the bottom of this image. The same-day full-sensor comparison used three files, with median wall-clock time lower for LibRaw on all three. These results describe separate paths through the two APIs on the measured host and versions.
