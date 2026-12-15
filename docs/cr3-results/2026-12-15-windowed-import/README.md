# CR3 import and focus stack memory, 15 December 2026

[Issue #506](https://github.com/carstenartur/Photographer/issues/506) · [Control fc16df7](https://github.com/carstenartur/Photographer/tree/fc16df7e972ef5bb72b795a625a1769c2d5f6de0) · [Candidate 947c0fe](https://github.com/carstenartur/Photographer/commit/947c0fe35177c437f2ead36407f1375cd9f3b256) in [PR #507](https://github.com/carstenartur/Photographer/pull/507)

For the three profiled recordings the new Java reader allocated **35.6–54.0 MiB less per full RGB16 image**. With ordinary heap headroom it took **1.0–11.3% longer** on those files in the main panel. Selecting every fourth row and column cut elapsed time by **49–62%** on the two tested RAWs. For a 512 × 512 region, elapsed time fell by **81–88%**. Under tight heap limits the same full-resolution imports took **37–43% less time**. The adaptive merge of 65 originals retained its exact PNG and completed with a 660 MiB heap.

[Full import measurements](imports.tsv) · [Repeat measurements](repeats.tsv) · [Sampling and heap limits](windows.tsv) · [Byte comparisons](fingerprints.tsv) · [Adaptive expansion](expansion.tsv) · [RAW merges](stack.tsv)

## Complete imports

Times are milliseconds per fresh image on four logical CPUs. Each cell represents the median of three process medians, with seven measured imports per process. Changes use the candidate as numerator. Negative percentages indicate shorter waits.

### Default RGB16

| Recording | Control | Candidate | LibRaw 0.22.3 | vs control | vs LibRaw |
|---|---:|---:|---:|---:|---:|
| G5 X II RAW | 514.4 | 572.6 | 709.9 | +11.3% | -19.3% |
| G5 X II C-RAW | 544.2 | 549.5 | 712.5 | +1.0% | -22.9% |
| EOS R RAW | 897.2 | 927.8 | 1118.8 | +3.4% | -17.1% |
| R5 II C-RAW | 203.3 | 211.0 | 683.9 | +3.8% | -69.2% |

Java used `ImageIO.read(File)` with the normal optical and tone settings. The R5 II macro lens had no matching profile. LibRaw used bilinear demosaicing, camera white balance, matrix and orientation, sRGB transfer and no automatic brightness. Its crop and colour processing differ. The R5 II result measures 4956 × 3232 in Java and 5118 × 3412 in LibRaw. These measurements compare the cost of obtaining each engine's RGB16 output. They cannot establish rendering equivalence or image quality.

### Native Bayer

| Recording | Control | Candidate | LibRaw 0.22.3 | vs control | vs LibRaw |
|---|---:|---:|---:|---:|---:|
| G5 X II RAW | 91.8 | 83.9 | 92.3 | -8.6% | -9.1% |
| G5 X II C-RAW | 70.4 | 71.7 | 74.6 | +1.8% | -3.9% |
| EOS R RAW | 131.2 | 125.8 | 125.4 | -4.1% | +0.3% |
| R5 II C-RAW | 108.4 | 119.1 | 100.1 | +9.8% | +18.9% |

The native read includes a caller-owned mosaic, with an explicit copy out of LibRaw. The G5 X II imports finished sooner in Java. The EOS R gap was 0.4 ms and the R5 II took about 19% longer in Java. This comparison includes parsing and output allocation. It cannot isolate entropy throughput.

### CPU and memory

A → B denotes control → candidate. CPU time sums work across threads. RSS is the median of each process's maximum resident set size, including warmup, heap, native buffers and runtime. Allocated bytes measure cumulative Java allocation during a read across all threads. The C probe has no equivalent allocation counter.

| RGB16 | Java CPU ms | LibRaw CPU ms | Java peak RSS MiB | LibRaw peak RSS MiB | Java allocated MiB |
|---|---:|---:|---:|---:|---:|
| G5 X II RAW | 1470 → 1600 | 1079 | 269.3 → 232.4 | 317.2 | 155.6 → 120.0 |
| G5 X II C-RAW | 1650 → 1590 | 954 | 264.8 → 228.9 | 317.0 | 156.3 → 120.7 |
| EOS R RAW | 2840 → 2890 | 1620 | 368.2 → 314.3 | 469.1 | 233.7 → 179.7 |
| R5 II C-RAW | 600 → 640 | 969 | 202.3 → 193.2 | 279.5 | 93.7 → 93.7 |

| Bayer | Java CPU ms | LibRaw CPU ms | Java peak RSS MiB | LibRaw peak RSS MiB | Java allocated MiB |
|---|---:|---:|---:|---:|---:|
| G5 X II RAW | 280 → 260 | 317 | 102.1 → 101.9 | 84.0 | 40.3 → 40.3 |
| G5 X II C-RAW | 190 → 170 | 264 | 111.8 → 111.6 | 83.9 | 40.9 → 40.9 |
| EOS R RAW | 400 → 390 | 404 | 121.8 → 122.3 | 123.9 | 60.2 → 60.2 |
| R5 II C-RAW | 330 → 330 | 340 | 110.2 → 110.5 | 82.9 | 37.9 → 37.9 |

The candidate had lower RGB16 peak RSS and shorter waits than LibRaw on all four recordings. Java spent more aggregate CPU time on the three profiled images. The native mosaic required less peak RSS with LibRaw on both G5 files and on the R5 II.

### Full-frame timing follow-up

All four Java medians rose in the main RGB16 panel. A second comparison reversed both file and engine order. Each fresh JVM performed seven warmups and nine measured imports. Entries show control → candidate in ms. The two comparisons remain separate to expose the scatter.

| Recording | Control first | Candidate first |
|---|---:|---:|
| G5 X II RAW | 518.3 → 547.5 | 472.5 → 549.9 |
| G5 X II C-RAW | 558.3 → 563.2 | 514.6 → 583.9 |
| EOS R RAW | 887.8 → 1065.7 | 844.4 → 937.7 |
| R5 II C-RAW | 186.7 → 182.8 | 173.3 → 185.1 |

With the matching optical profiles the candidate was slower in both orders. On the R5 II the difference changed sign.

## Five changes in order

### 1. Optical scratch storage (PERF7)

An even, dense sRGB16 frame large enough for a 32 × 32 patch uses two opposed sliding strips. Each worker handles a range of columns. Overwrite waits until the strip has joined and later patches cannot reach the source row. The largest absolute radial scale over all interpolation knots, the outer colour scale, half a patch and a rounding allowance determine the delay. The original full-plane path remains available for other layouts.

A 28-row prototype took 557.3 ms on the G5 RAW. Grouping four blocks into 112 rows took 443.5 ms against a 448.8 ms full-plane control, with six warmups and six measured imports. This single screen selected the strip size. The complete comparison above is the basis for the memory claim.

A follow-up varied the strip height alone in the final code, with five warmups and seven timed calls in each order. On the EOS R, 112/224/448 rows took 881.7/853.2/812.0 ms in one round and 933.0/964.0/940.0 ms in the other. The 224-row variant was faster in both G5 runs and added 2.3 MiB per import. We kept 112 rows because larger windows increased allocation on both cameras and the timing advantage did not hold across both files.

### 2. Source regions and sampling (PERF8)

A small region bounds both interpolation taps of each selected colour channel before demosaicing. A broad region retains full source development and skips unrequested optical calculations. With a stride of four in both directions, the G5 output measures 1374 × 917 and the EOS R 1686 × 1125. Each pair below gives control → final candidate in ms, using three warmups and five measured reads.

| Recording | First run | Reversed order |
|---|---:|---:|
| G5 X II RAW | 587.5 → 225.6 (-61.6%) | 534.9 → 263.5 (-50.7%) |
| EOS R RAW | 823.4 → 419.0 (-49.1%) | 870.4 → 424.0 (-51.3%) |

We also measured a 512 × 512 ImageIO source region at (1873, 1357) with unit stride. Use the same probe with `--mode rgb16` and insert `param.setSourceRegion(new java.awt.Rectangle(1873, 1357, 512, 512))` immediately before `return reader.read(0, param)`. The image fingerprints matched across both revisions. Each value is the median of five timed reads after three warmups. The G5 allocation fell from 157.1 to 4.2 MiB per read and the EOS R from 235.2 to 4.4 MiB. Peak RSS fell from 266.5 to about 81 MiB on the G5 and from 359–371 to about 81 MiB on the EOS R.

| Recording | First run, ms | Reversed order, ms |
|---|---:|---:|
| G5 X II RAW | 460.4 → 85.5 (-81.4%) | 393.0 → 66.9 (-83.0%) |
| EOS R RAW | 787.9 → 94.9 (-88.0%) | 767.6 → 94.6 (-87.7%) |

With the strip code already present, switching just the sampling path reduced the G5 times from 489.7 to 300.2 ms and 492.7 to 261.2 ms. The EOS R pairs were 797.0 to 455.6 ms and 850.0 to 391.7 ms. Input grid and output fingerprints stayed fixed.

### 3. Full-frame RGB16 with a limited heap (PERF9)

The planner reserves the actual optical window. Contiguous completed rows are copied together. The old full-plane reserve triggered compact single-worker processing on each of five calls per process, including two warmups. The candidate kept parallelism and the same output. Both arms used G1 with equal initial and maximum heap, 172 MiB on the G5 X II and 256 MiB on the EOS R. Times are control → final candidate in ms over three measured imports per process.

| Recording | First run | Reversed order |
|---|---:|---:|
| G5 X II RAW | 797.6 → 478.1 (-40.1%) | 823.1 → 520.1 (-36.8%) |
| EOS R RAW | 1485.8 → 866.3 (-41.7%) | 1829.8 → 1040.9 (-43.1%) |

Against the preceding sampled implementation with the old reservation, the two G5 pairs were 785.4 → 474.8 and 772.6 → 473.8 ms. The EOS R pairs were 1397.1 → 802.6 and 1365.3 → 953.6 ms. These are elapsed-time gains from parallel work. Peak RSS can stay level or rise. Interleaving the four patch planes, unrolling colour work, altering the patch stride and changing the transfer lookup did not show a repeatable advantage.

### 4. Adaptive C-RAW detail coefficients (PERF10)

The decoder precomputes factors for the three allowed gains over the permitted quantization range. Map entries are checked before the lookup. Two-row averages, tails and coefficient multiplication retain their original rounding. This targets work after the entropy reader. Reading runs differently, relocating the range check, changing sign extraction and fusing expansion into entropy decoding gave mixed or slower results. For example, on frame 499 the original detail replay took 132.2 and 135.7 ms and the alternate sign calculation took 138.0 and 137.1 ms.

The isolated [group expansion probe](../../../scripts/benchmarks/adaptive-groups/AdaptiveGroups.java) replayed identical decoded rows. Only the adaptive factor computation changed. Each JVM used one CPU, Serial GC, 128–512 MiB heap, 12 warmups and 21 measured replays. Every expanded coefficient hash matched. These are stage timings in ms, control → candidate.

| R5 II frame | Control first | Candidate first |
|---|---:|---:|
| 000 | 16.23 → 11.28 | 16.14 → 16.04 |
| 499 | 16.10 → 11.50 | 16.31 → 11.06 |
| 998 | 16.14 → 13.49 | 15.81 → 11.43 |

The factor table improved all six isolated medians. The complete R5 II mosaic in the main panel took longer. No speedup of the entropy reader is inferred.

### 5. Adaptive focus stack (PERF11)

Registration borrows the moving frame during estimation, retaining its coarser levels. The age since the winning exposure saturates at three. Eight ages share a short and each band expands one row at a time for scalar or SIMD updates. The accumulation buffers keep full floating-point precision.

The [65-frame replay](../../focus-benchmark.md#reproduce-the-canon-experiment) used four logical CPUs, a 1 GiB heap and a 768 MiB processing budget. One warmup preceded three measured merges in each JVM. Input verification precedes timing. RAW development, registration, fusion and PNG encoding are timed. Each process adjusted ten frames and produced SHA-256 `97b155b14d386cfead34f87c345ed3f627935abcb00cca4cc5b7526e2f457caf`. The candidate used about 26.7 MiB less Java allocation per merge. It took longer in both pairs, and the sign of the peak RSS change reversed.

| Pair | Java arm | Wall s | CPU s | Allocated MiB | Peak RSS MiB |
|---|---|---:|---:|---:|---:|
| 1 | control | 15.88 | 44.23 | 703.0 | 1042.1 |
| 1 | candidate | 18.63 | 52.53 | 676.3 | 1105.3 |
| 2 | candidate | 15.94 | 45.35 | 676.2 | 1105.2 |
| 2 | control | 15.22 | 42.99 | 703.1 | 1154.8 |

At `-Xmx660m` the service budget was 519,045,120 bytes (495 MiB). The control requested 531,289,312 bytes, fell back to embedded previews and failed the replay's full-RAW assertion. The [candidate run](tight-stack.json) kept all 65 RAW frames, took a median 25.63 s and matched the larger-heap PNG. This is a capacity test. LibRaw has no corresponding merge in the comparison.

## Verification and reproduction

- The [input and output hashes](fingerprints.tsv) cover the 13 original files from the [previous panel](../2026-12-15-profiled-import/fingerprints.tsv). For each, compare the `--dump` output with `cmp`. The candidate matched LibRaw's complete PGM mosaic across 297,843,056 samples and the control's complete RGB16 PPM across 840,638,016 samples. Timed runs also hashed all samples outside the timed interval. FNV-1a uses low byte first.
- Two Java class loaders decoded all 999 [R5 II originals by jjjsood](https://huggingface.co/datasets/jjjsood/focus-stack-sample) (CC BY 4.0). `Arrays.mismatch` found no differences in 19,194,610,176 native samples. Use the [pinned fetcher](../../../scripts/fetch_focus_stack.py) and the [focus study instructions](../../focus-benchmark.md#reproduce-the-canon-experiment) for the subset. Java 21 with a single logical CPU reproduced the eight Java 25 fingerprints for the four timed originals.
- On both profiled RAWs the region check compared each channel of 32 selections with a full render, across EXIF orientations 1, 3, 6 and 8. For each orientation use the bottom-right 96 × 77, top-left 13 × 16, an interior 209 × 111 and a single pixel. Use a unit stride on the top-left rectangle and steps of 3 × 2 elsewhere.
- The host was Linux x86-64 on AMD EPYC 9V74 with OpenJDK 25.0.5. For each revision run `mvn -pl canon-cr3-imageio -am -DskipTests package`. Compile [Cr3ImportProbe](../../../canon-cr3-benchmark/src/main/java/com/photographer/focusstack/cr3/benchmark/Cr3ImportProbe.java) with `javac --release 21`. Use the probe classes, the six packaged CR3 modules and slf4j-api 2.0.20 as the Java classpath. The [C client](../../../scripts/benchmarks/libraw_bench.c) used the [prebuilt LibRaw package](../../cr3/import-comparison-2026-11-22/manifest.json) with libraw_r SHA-256 `acc9aa0b27bc6b6712ec3c07854807aadb930790c8f0384c18a063081c15d055`.
- Follow the [probe build instructions](../../../scripts/benchmarks/README.md). Use `sample.cr3`, the G5 IQ3 ending 02, `eosr-iso-low.cr3` and `frame_499.CR3`. Each read opens the input, parses and decodes it, creates a caller-owned result and closes the input. File cache and JVM are warm. Explicit Java GC, output checks, startup and provider discovery are outside the timer. No developed result is cached.

```bash
probe=com.photographer.focusstack.cr3.benchmark.Cr3ImportProbe
taskset -c 0-3 java -Djava.awt.headless=true -Xms24m -Xmx768m -XX:+UseSerialGC   -XX:ActiveProcessorCount=4 --add-modules=jdk.incubator.vector -cp "$cp" "$probe"   --mode default --workers 0 --gc-between --input "$file" --warmup 5 --iterations 7 --checksum
OMP_NUM_THREADS=4 OMP_THREAD_LIMIT=4 OMP_DYNAMIC=FALSE taskset -c 0-3 "$libraw_bench"   --mode rgb16 --transfer srgb --quality 0 --wb camera --auto-bright 0 --orientation camera   --input "$file" --warmup 5 --iterations 7 --checksum
```

For the native mosaic use `--mode sensor` in both clients and `--transfer linear` in C. For sampling use Java `--mode rgb16 --subsample-x 4 --subsample-y 4`. The main panel rotated file order across three rounds and reversed engine order on alternate files. Starting orders were control/candidate/LibRaw, LibRaw/candidate/control and candidate/LibRaw/control. In total 72 processes timed 504 imports. The 65-frame runs, additional packaged grid and heap checks and the strip-height follow-up used logical CPUs 5–8. The 512 × 512 region runs used CPUs 0–3. Other work ran concurrently on separate CPU sets on this shared host. The values describe these captures and this configuration.

In [windows.tsv](windows.tsv), `strip28` and `strip112` are the strip prototypes, `grid` adds output selection, and `plan` adds the restricted workspace reservation and bulk copies. The intermediate measurements used class overrides compiled against the unchanged control. The control and candidate rows in the grid and heap tests use the packaged endpoints. The strip follow-up uses `candidate` for 112 rows and `strip224` and `strip448` for temporary versions with only the `STRIP` constant changed. The group probe used the changed quantization class alone. The focus replay used the corresponding CR3 JARs and the changed application classes on the same test classpath.
