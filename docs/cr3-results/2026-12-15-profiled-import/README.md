# Profiled RGB16 and native CRX import performance

15 December 2026 · [Experiment #503](https://github.com/carstenartur/Photographer/issues/503) · [Control 9fff8aa](https://github.com/carstenartur/Photographer/tree/9fff8aa5f8df866037ec432099971a726c47f80a) · [Candidate 02774fd](https://github.com/carstenartur/Photographer/commit/02774fd02b77bb1741a30b99d4c59b9b9afedf22) in [PR #504](https://github.com/carstenartur/Photographer/pull/504)

The standard RGB16 import took **16.3–29.8% less time** on the three originals with supported optical profiles. All 13 pairs of complete Bayer and RGB16 fingerprints matched the control. A separate comparison of all 999 EOS R5 Mark II frames found zero differences across 19,194,610,176 sensor samples. On the four-file timing panel the native Bayer fingerprints also matched LibRaw 0.22.3. The R5 Mark II macro capture has no matching optical profile and serves as a control for changes outside lens correction.

[Individual process results and all elapsed times](imports.tsv) · [Input and image fingerprints](fingerprints.tsv) · [Adaptive expansion trials](expansion.tsv)

## Complete imports

Milliseconds per new image on four logical CPUs. Each entry is the median of three process medians. A negative change means less wall time relative to the Java control. The comparison includes file opening, parsing, decoding, creating a caller-owned image and closing the input.

### Standard RGB16

| Recording | Control | Candidate | LibRaw | Java change |
|---|---:|---:|---:|---:|
| G5 X II RAW | 673.6 | 563.7 | 692.9 | -16.3% |
| G5 X II C-RAW | 757.3 | 531.9 | 643.7 | -29.8% |
| EOS R RAW | 1302.0 | 1004.9 | 1090.5 | -22.8% |
| R5 II C-RAW | 185.4 | 216.7 | 713.9 | +16.9% |

The two Java arms call `ImageIO.read(File)` with unchanged defaults. LibRaw uses bilinear demosaicing, camera white balance and matrix, camera orientation and sRGB transfer without automatic brightness. These renderings differ in colour and crop. For example, the R5 develops to 4956 × 3232 in Java and 5118 × 3412 in LibRaw. This measures the cost of obtaining each image and makes no ranking of image quality.

#### R5 Mark II follow-up

Frame 499 took 16.9% longer in the main RGB16 comparison, despite a 6.0% improvement for its native mosaic. We repeated the complete Java import on that frame and both ends of the series. These additional processes used eight warmups and eleven timed reads each on the same CPUs, alternating the starting revision. Each pair is control → candidate in ms. The follow-up is separate from the original panel.

| Frame | Control first | Candidate first | Control first | Candidate first |
|---|---:|---:|---:|---:|
| frame_000.CR3 | 210.0 → 212.1 | 192.9 → 203.9 | — | — |
| frame_499.CR3 | 184.0 → 203.1 | 214.7 → 184.9 | 211.9 → 204.6 | 202.7 → 181.8 |
| frame_998.CR3 | 203.8 → 197.0 | 192.5 → 189.7 | — | — |

The candidate finished sooner in three of four repeats of frame 499, both repeats of frame 998 and neither repeat of frame 000. For frame 499, the medians across the four additional processes were 207.3 ms for the control and 194.0 ms for the candidate. The original slowdown did not repeat consistently, and these observations do not establish an RGB16 improvement across the sweep.

### Full Bayer mosaic

| Recording | Control | Candidate | LibRaw | Java change |
|---|---:|---:|---:|---:|
| G5 X II RAW | 126.4 | 100.2 | 86.5 | -20.7% |
| G5 X II C-RAW | 79.9 | 73.2 | 70.9 | -8.5% |
| EOS R RAW | 155.2 | 120.7 | 133.2 | -22.2% |
| R5 II C-RAW | 103.6 | 97.4 | 94.7 | -6.0% |

LibRaw is quicker on both G5 files and on the R5, while Java is quicker on the EOS R. The Java probe uses the ImageIO sensor mode. The C probe copies the native mosaic before closing LibRaw. A caller willing to borrow LibRaw storage can avoid that copy. Neither figure isolates the entropy reader. Run order and host load matter, especially on the smaller time differences.

### CPU and memory

Values with arrows compare control → candidate. CPU time is summed across threads in milliseconds. Peak RSS is the process high-water mark in MiB, including startup, JVM and warmups. The last column is the reduction in per-read Java thread allocations in KiB. It includes all threads, unlike a snapshot of live heap.

| RGB16 | Java CPU | LibRaw CPU | Java RSS | LibRaw RSS | Saved KiB |
|---|---:|---:|---:|---:|---:|
| G5 X II RAW | 2200 → 1590 | 1035 | 266.6 → 267.3 | 317.3 | 128 |
| G5 X II C-RAW | 2370 → 1660 | 921 | 265.8 → 263.3 | 317.1 | 874 |
| EOS R RAW | 4240 → 3070 | 1561 | 369.0 → 366.6 | 469.1 | 128 |
| R5 II C-RAW | 580 → 640 | 1047 | 201.6 → 201.3 | 279.5 | 464 |

| Bayer | Java CPU | LibRaw CPU | Java RSS | LibRaw RSS | Saved KiB |
|---|---:|---:|---:|---:|---:|
| G5 X II RAW | 350 → 290 | 307 | 102.0 → 102.0 | 84.1 | 128 |
| G5 X II C-RAW | 190 → 200 | 242 | 113.6 → 112.8 | 83.9 | 874 |
| EOS R RAW | 450 → 370 | 435 | 122.1 → 122.7 | 123.8 | 128 |
| R5 II C-RAW | 330 → 280 | 331 | 109.9 → 110.0 | 82.9 | 464 |

The Java profiled imports use more aggregate CPU time than LibRaw. For RGB16, Java peak RSS is lower on all four recordings. For the native mosaic, LibRaw uses less process memory on three recordings. The change reduces wall time by sharing calculations while retaining the four-worker budget. Smaller read buffers lower allocation, but they do not establish an equivalent reduction in process RSS.

## Decisions

**PERF3 · Optical calculation.** For dense even-sized sRGB16 banks, a worker processes four reflected 28 × 28 output blocks. The corresponding 32 × 32 source patches fit in the original worker tile. Opposite sites share the same squared radius. Evaluate their projected coordinates separately so subtraction, rounding and bilinear tap order are preserved. If any tap misses the estimated patch, recompute all four blocks from the unchanged bank. Translated rasters, odd dimensions, RGB8 and linear data keep the general sampler. Testing against a translated view covers both curvature signs and extreme distortion.

The optical-only screen on the G5 and EOS R reduced CPU time from 1990 to 1530 ms and 3440 to 2610 ms. A second fast path for tone increased those candidate times to 1640 and 2730 ms. Keep the existing tone curve. Earlier alternatives with conditional clamps, split loops or projected corners alone gave mixed results. The table below checks full imports with the combined candidate on Java 21 without the vector module. Each pair shows control → candidate in ms.

| Recording | Control first | Candidate first |
|---|---:|---:|
| G5 X II RAW | 933.0 → 746.3 | 654.5 → 487.9 |
| G5 X II wide | 771.7 → 665.5 | 660.4 → 604.9 |
| EOS R RAW | 1309.1 → 884.1 | 1130.2 → 774.1 |

**PERF4 · Prediction.** Carry a local bit word and Rice width across complete codes. A 256-byte transition table uses the existing half-unit thresholds. Runs, incomplete codes and escapes return to the bounded reader. Invalid samples still report the consumed input. In the initial one-worker screen, changing the prediction loop alone reduced wall time from 230.8 to 207.7 ms on the G5 RAW and 349.5 to 292.5 ms on the EOS R. The final one-worker comparison including the new windows gave 255.8 → 203.8 and 392.5 → 309.1 ms respectively.

**PERF5 · Adaptive expansion.** Expand complete groups of two or four coefficients without checking the band edge for each coefficient. Keep an explicit tail for the last incomplete group. The [isolated replay](../../../scripts/benchmarks/adaptive-groups/AdaptiveGroups.java) copies entropy-decoded rows and expands the original quantizer map across 24 detail bands. Only the expansion class changes. SHA-256 covers every expanded signed coefficient in big-endian order. These timings include row copies and exclude input and entropy decoding. They quantify the stage only.

| R5 Mark II frame | Control first, ms | Candidate first, ms |
|---|---:|---:|
| 000 | 43.86 → 20.30 | 37.31 → 17.01 |
| 499 | 27.45 → 24.95 | 30.03 → 26.05 |
| 998 | 46.00 → 21.48 | 27.55 → 25.88 |

**PERF6 · Buffer allocation.** A lossless plane now reads up to 16 KiB ahead instead of 32 KiB. Ten live C-RAW windows reserve up to 44 KiB per plane instead of 160 KiB. Four coarse bands receive 2 KiB each, three middle bands 4 KiB each and three fine bands 8 KiB each. Each window is capped at the payload size. A separate prototype shared horizontal wavelet row arrays. The sparse-row test `separatesPhysicalRowStrideFromCroppedSynthesisExtent` caught stale values. That prototype was discarded and its C-RAW timings excluded. The candidate retains independent lifting buffers.

## Reproduction

Use an AMD EPYC 9V74 Linux host, OpenJDK 25.0.5 and the [public probes](../../../scripts/benchmarks/README.md). Build the baseline CR3 modules and compile the Java probe with `javac --release 21`. Put only its classes, the six CR3 runtime JARs and slf4j-api 2.0.20 on the baseline classpath. Compile the candidate's changed runtime Java sources with `javac --release 21 -g -parameters` against that classpath, and prepend the resulting classes for the candidate arm. Use the same [prebuilt packages and C client](../../cr3/import-comparison-2026-11-22/manifest.json) as the previous 0.22.3 comparison. The thread-safe library SHA-256 is `acc9aa0b27bc6b6712ec3c07854807aadb930790c8f0384c18a063081c15d055`.

Use the input names and SHA-256 values in the fingerprint table. The G5 and R originals are under `canon-cr3-imageio/src/test/resources/samples`. The [R5 macro sweep](https://huggingface.co/datasets/jjjsood/focus-stack-sample) by jjjsood is licensed under [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/). Use [the pinned fetcher](../../../scripts/fetch_focus_stack.py) with `--count 3` for frames 000, 499 and 998. For the full sweep, read all 999 native mosaics in two separate class loaders, one per Java revision. Compare each pair of 5376 × 3574 short arrays with `Arrays.mismatch` before releasing the arrays. The timing panel uses frame 499, G5 sample.cr3, G5 IQ3 ending 02 and EOS R ISO low.

```bash
probe=com.photographer.focusstack.cr3.benchmark.Cr3ImportProbe
taskset -c 0-3 java -Djava.awt.headless=true -Xms24m -Xmx768m -XX:+UseSerialGC \
  -XX:ActiveProcessorCount=4 --add-modules=jdk.incubator.vector -cp "$cp" "$probe" \
  --mode default --workers 0 --gc-between --input "$file" --warmup 5 --iterations 7 --checksum
OMP_NUM_THREADS=4 OMP_THREAD_LIMIT=4 OMP_DYNAMIC=FALSE taskset -c 0-3 "$libraw_bench" \
  --mode rgb16 --transfer srgb --quality 0 --wb camera --auto-bright 0 --orientation camera \
  --input "$file" --warmup 5 --iterations 7 --checksum
```

For Bayer, use `sensor` in both probes and `--transfer linear` in C. Full hashes use FNV-1a on unsigned 16-bit samples, low byte first, outside the timer. File-system cache and JVM are warm. Explicit Java GC, startup, provider discovery and output serialization are outside timing. Repeat in three fresh processes per combination. Rotate the file order and reverse the engine order on alternate files. The first, second and third rounds start with the orders control/candidate/LibRaw, LibRaw/candidate/control and candidate/LibRaw/control before file-specific reversal. No decoded image is cached. These are shared-host observations. Other validation tasks ran on separate CPU sets from the main panel. The additional Java 21 controls used logical CPUs 5–8, four warmups and five measured reads per process in two orders. The one-worker controls used a single logical CPU with a one-worker limit. In imports.tsv, panel, java21, single and follow identify separate experiments. The 120 processes produced 880 timed imports. Additional untimed checks compared both Java revisions on all 13 originals. The isolated one-worker C-RAW medians were mixed, including a change from 268.6 to 281.8 ms on frame 998.

For the expansion replay, compile the standalone Java file against the same baseline classpath. Run each frame in both orders, changing only `CrxAdaptiveQuantization` and its nested class.

```bash
taskset -c 5 java -XX:+UseSerialGC -Xms128m -Xmx512m -cp "$cp" \
  com.photographer.focusstack.cr3.raw.codec.AdaptiveGroups "$file" 8 15
```

The expansion screen overlapped part of the Java 21 control measurements. Its CPU medians and exact coefficient hashes are included to distinguish computation from scheduling. The results describe these files and hardware only.
