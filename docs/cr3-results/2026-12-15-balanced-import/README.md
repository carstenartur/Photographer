# Full-resolution CR3 imports after balancing optical work

15 December 2026 · [Experiment #509](https://github.com/carstenartur/Photographer/issues/509) · [Control](https://github.com/carstenartur/Photographer/tree/52623482c88f3cef35c1dde1fd4e0777d7e92360) · [Final reader](https://github.com/carstenartur/Photographer/tree/5d271d039d562ac74182fff331c0a2f98d5c3b4a) · [Experimental reader](https://github.com/carstenartur/Photographer/tree/fa02bc0eb0056008b062ba273ddbb65995cb2fc2)

Full RGB16 import took **15.3% less time on the G5 X II RAW and 11.5% less on the EOS R RAW** than with the previous strip scheduler. Both improved in all three rounds. The G5 X II C-RAW median fell 3.2%, with one slower round. The R5 II lens had no matching profile. Its change illustrates host variability and cannot be attributed to the scheduler.

**Decision.** Keep the optical scheduler. The proposed CRX detail change did not show a consistent advantage in packaged builds. The final reader uses the control codec and adds a regression test covering all 256 initial bytes.

[Final RGB16 data](final-imports.tsv) · [Native checks](serial.tsv) · [Paired stages](paired-stages.tsv) · [Shared-host panel](imports.tsv) · [Reverse-order checks](repeats.tsv) · [Prototype replays](replays.tsv) · [Single-change imports](isolated-changes.tsv) · [Input and output hashes](../2026-12-15-windowed-import/fingerprints.tsv)

## Final reader compared with LibRaw 0.22.3

### Default RGB16

After removing the experimental prefix change we ran the three readers consecutively, without concurrent local benchmarks or builds. Each timing represents the median of three process medians, with five warmups and seven timed imports per process. Changes use the final reader as numerator. The Java control (`5262348`) includes [PR #507](https://github.com/carstenartur/Photographer/pull/507). The final build (`5d271d0`) adds [PR #510](https://github.com/carstenartur/Photographer/pull/510).

| Recording | Control ms | Final ms | LibRaw ms | vs control | vs LibRaw |
|---|---:|---:|---:|---:|---:|
| G5 X II RAW | 569.1 | 481.8 | 690.0 | -15.3% | -30.2% |
| G5 X II C-RAW | 585.4 | 566.4 | 747.0 | -3.2% | -24.2% |
| EOS R RAW | 1044.1 | 924.3 | 1211.8 | -11.5% | -23.7% |
| R5 II C-RAW | 257.8 | 216.3 | 599.9 | -16.1% | -63.9% |

| RGB16 | Java CPU ms | LibRaw CPU ms | Java peak RSS MiB | LibRaw peak RSS MiB | Java allocated MiB |
|---|---:|---:|---:|---:|---:|
| G5 X II RAW | 1690 → 1510 | 1074 | 233.5 → 235.6 | 317.2 | 120.0 → 120.0 |
| G5 X II C-RAW | 1740 → 1890 | 1008 | 230.8 → 230.2 | 317.0 | 120.7 → 120.7 |
| EOS R RAW | 3010 → 3060 | 1640 | 314.7 → 307.2 | 469.1 | 179.7 → 179.7 |
| R5 II C-RAW | 850 → 680 | 969 | 194.8 → 202.4 | 279.6 | 93.7 → 93.7 |

Process CPU time sums work across threads. Peak RSS is the median of process maxima in MiB, including warmup, heap, native buffers and runtime. Java allocation covers all threads per read. Native allocation was not instrumented. Arrows run from control to final. On the three profiled captures Java finished 23.7–30.2% sooner than LibRaw with 25.7–34.5% lower peak RSS, using more aggregate CPU time. Compared with the Java control, allocation is unchanged to 0.1 MiB and RSS moved in both directions. The improvement concerns elapsed time.

`ImageIO.read(File)` develops a full-resolution sRGB16 image with the normal optical and camera-tone settings. The R5 II macro lens has no matching optical profile. LibRaw uses its bilinear mode, camera white balance, sRGB transfer and camera orientation, with auto-brightening off. Image bounds and colour rendering differ. The measurements compare the time to obtain usable outputs. Byte agreement applies to Java RGB16 across revisions and to native samples across both readers.

### Native Bayer

The final and control codec classes are identical. In this additional series we ran only one benchmark process at a time. Both clients return a caller-owned mosaic, including the copy out of LibRaw. The control represents the unchanged final sensor path. Compare the experimental column with the paired stage results below.

| Input | Final / experiment / LibRaw, ms | Final / experiment / LibRaw, reversed order, ms |
|---|---:|---:|
| R5 II 499 | 106.4 / 95.4 / 134.7 | 98.8 / 97.2 / 78.1 |
| G5 X II C-RAW | 74.2 / 62.9 / 78.5 | 68.8 / 80.1 / 68.8 |
| EOS R RAW | 114.3 / 109.3 / 142.0 | 116.7 / 132.1 / 137.4 |

For the same two runs, pairs below show the original order followed by the reverse order.

| Input | Java CPU ms | LibRaw CPU ms | Java peak RSS MiB | LibRaw peak RSS MiB |
|---|---:|---:|---:|---:|
| R5 II 499 | 320.0 / 290.0 | 330.2 / 271.8 | 108.4 / 108.7 | 83.0 / 82.9 |
| G5 X II C-RAW | 190.0 / 180.0 | 260.3 / 234.3 | 113.1 / 112.6 | 83.8 / 84.0 |
| EOS R RAW | 350.0 / 360.0 | 436.9 / 455.4 | 122.5 / 122.1 | 123.8 / 123.8 |

The R5 II result against LibRaw changed sign with order. Java took 106.4 and 98.8 ms versus 134.7 and 78.1 ms. The experimental prefix shortened these two particular reads, but the paired detail test below failed to reproduce a reliable gain. The EOS R control finished sooner in both orders. The G5 X II difference shrank to under 0.1 ms in the second run.

## Shared-host cross-check

These earlier measurements test the [full-plane reader](https://github.com/carstenartur/Photographer/tree/fc16df7e972ef5bb72b795a625a1769c2d5f6de0) (`fc16df7`), control and **experimental** reader (`fa02bc0`, both changes together). They use the same three-process design with other jobs on separate CPU sets on the host. A lossless import exercises neither the CRX detail loop nor, for Bayer, optical correction. Large shifts there indicate scheduling noise. Keep these results separate from the final RGB16 panel above.

| RGB16, ms | Full plane | Control | Experiment | LibRaw | vs control | vs LibRaw |
|---|---:|---:|---:|---:|---:|---:|
| G5 X II RAW | 563.2 | 645.7 | 548.5 | 759.4 | -15.1% | -27.8% |
| G5 X II C-RAW | 561.6 | 629.3 | 559.7 | 800.9 | -11.1% | -30.1% |
| EOS R RAW | 1032.1 | 1274.0 | 893.1 | 1258.0 | -29.9% | -29.0% |
| R5 II C-RAW | 186.6 | 204.1 | 206.7 | 576.0 | +1.3% | -64.1% |

| Native Bayer, ms | Control / final | Experiment | LibRaw | vs control | vs LibRaw |
|---|---:|---:|---:|---:|---:|
| G5 X II RAW | 101.2 | 100.4 | 86.9 | -0.8% | +15.6% |
| G5 X II C-RAW | 72.4 | 71.2 | 75.5 | -1.6% | -5.7% |
| EOS R RAW | 131.5 | 170.1 | 151.4 | +29.3% | +12.3% |
| R5 II C-RAW | 134.5 | 115.7 | 95.5 | -14.0% | +21.2% |

Here arrows run from control to experiment. Three-number columns start with the full-plane reader. The control column applies to the final native reader.

| RGB16 | Java CPU ms | LibRaw CPU ms | Java peak RSS MiB | LibRaw peak RSS MiB | Java allocated MiB |
|---|---:|---:|---:|---:|---:|
| G5 X II RAW | 1760.0 → 1550.0 | 1051.0 | 265.4 → 232.9 → 233.1 | 317.3 | 155.6 → 120.0 → 120.0 |
| G5 X II C-RAW | 1670.0 → 1720.0 | 1064.7 | 265.5 → 231.1 → 229.7 | 317.1 | 156.3 → 120.7 → 120.7 |
| EOS R RAW | 2950.0 → 2750.0 | 1855.3 | 367.6 → 316.1 → 314.5 | 469.1 | 233.7 → 179.7 → 179.7 |
| R5 II C-RAW | 530.0 → 590.0 | 913.2 | 202.3 → 200.9 → 202.6 | 279.6 | 93.7 → 93.7 → 93.7 |

| Bayer | Java CPU ms | LibRaw CPU ms | Java peak RSS MiB | LibRaw peak RSS MiB | Java allocated MiB |
|---|---:|---:|---:|---:|---:|
| G5 X II RAW | 230.0 → 260.0 | 293.8 | 101.9 → 101.8 | 84.1 | 40.3 → 40.3 |
| G5 X II C-RAW | 180.0 → 170.0 | 218.3 | 112.8 → 113.5 | 83.9 | 40.9 → 40.9 |
| EOS R RAW | 350.0 → 390.0 | 445.0 | 122.1 → 122.9 | 123.9 | 60.2 → 60.2 |
| R5 II C-RAW | 270.0 → 290.0 | 329.0 | 109.2 → 108.9 | 83.0 | 37.9 → 37.9 |

### Reverse-order checks

Two further runs on logical CPUs 5–8 reversed both file order and program order within each mode. Each fresh process performed seven warmups and nine measured imports. Column values always follow the order in the header, regardless of execution order.

| Profiled RGB16 | Control / experiment | Control / experiment, reversed run |
|---|---:|---:|
| G5 X II RAW | 979.1 / 727.1 | 716.8 / 827.9 |
| G5 X II C-RAW | 854.2 / 670.5 | 563.2 / 538.1 |
| EOS R RAW | 987.1 / 1389.1 | 936.4 / 924.4 |

| Native C-RAW | Control / experiment / LibRaw | Control / experiment / LibRaw, reversed run |
|---|---:|---:|
| R5 II 000 | 149.7 / 130.9 / 150.7 | 99.3 / 104.1 / 97.1 |
| R5 II 499 | 104.6 / 93.4 / 90.8 | 100.2 / 101.8 / 109.0 |
| R5 II 998 | 165.4 / 121.6 / 133.7 | 103.1 / 95.7 / 95.1 |
| G5 X II C-RAW | 96.0 / 88.3 / 139.3 | 65.7 / 65.5 / 70.9 |

The G5 X II C-RAW RGB16 read was faster in both orders. On the other two profiled images the direction changed. In the native reads, only frame 998 showed a reduction in both R5 II runs. A single benchmark order can give a misleading impression of the gain.

## Isolated changes

### PERF12. Balance the work inside an optical strip

A projected patch can miss a required interpolation tap. Such blocks require a second pass. With static column ownership, a thread can finish early while another works through a more expensive region. Workers now take up to four 28 × 28 blocks at a time from the same 112-row strip. Each block also handles the three reflections. Workers still have private tiles and write disjoint output areas. A strip must complete before any delayed source rows are overwritten.

Table entries show control → candidate. The first pair used a class override. The second used the two packaged readers. Each JVM alternated 16 timed replays per reader after six warmups. Only the optical stage is timed.

| Original | Prototype, ms | Packaged, ms |
|---|---:|---:|
| G5 X II RAW | 268.30 → 221.68 | 431.29 → 323.01 (-25.1%) |
| EOS R RAW | 522.36 → 490.35 | 486.57 → 429.54 (-11.7%) |
| G5 X II C-RAW | 292.85 → 253.82 | 265.49 → 254.83 (-4.0%) |
| G5 X II wide | 297.72 → 254.74 | 356.07 → 305.87 (-14.1%) |

With packaged builds the optical stage took 4.0–25.1% less time on these four inputs. These are isolated stage measurements. Across the six prototype comparisons the optical stage took 6.1–17.4% less time. Replacing only the scheduler reduced full import time on both profiled RAWs in both process orders. Contiguous and cyclic static partitions and a packed sRGB threshold table each lost all four full-import comparisons. Grouping tap checks with the new schedule gave mixed isolated results. A reciprocal-based alternative increased the optical cost. The simpler schedule retains the original interpolation arithmetic.

### PERF13. Align the CRX width lookup

The experimental reader shifted a copy of the word left by one if the run guard was present. That allowed a fixed shift to select the six high bits in both cases. It advanced by the original symbol size. The fallback handles long codes, runs and refills as before. No new lookup table is needed.

Control → experimental prefix for all physical detail rows, after twelve warmups and with thirty timed replays per reader. The first two packaged runs reversed the initial reader and file order. Each replay includes row decoding, without wavelet synthesis, file parsing or image allocation.

| Original | Prototype, ms | Packaged, experiment first | Packaged, control first |
|---|---:|---:|---:|
| R5 II 000 | 144.41 → 131.72 | 168.95 → 166.01 (-1.7%) | 148.83 → 163.76 (+10.0%) |
| R5 II 499 | 145.92 → 135.84 | 145.77 → 147.12 (+0.9%) | 159.32 → 167.03 (+4.8%) |
| R5 II 998 | 137.19 → 130.66 | 159.01 → 152.16 (-4.3%) | 150.50 → 144.57 (-3.9%) |
| G5 X II C-RAW | 85.41 → 86.66 | 98.11 → 104.68 (+6.7%) | 90.08 → 96.39 (+7.0%) |

We repeated the two packaged runs three more times with fresh JVMs and rotated file order. Across all eight paired runs per recording, the change won 11 of 24 R5 II comparisons (median change +0.9%). The table gives the median of within-process percentage changes. The R5 II inputs are from one scene. The decision to remove the change was taken during the repeated runs when 5 of the first 14 R5 II pairs were faster. The table includes the completed repeat series.

| Original | Pairs | Faster | Wall time change | Thread CPU change |
|---|---:|---:|---:|---:|
| R5 II 000 | 8 | 4 | +0.4% | +2.1% |
| R5 II 499 | 8 | 4 | -1.2% | -0.9% |
| R5 II 998 | 8 | 3 | +3.3% | +4.5% |
| R5 II combined | 24 | 11 | +0.9% | +2.1% |
| G5 X II C-RAW | 8 | 6 | -0.6% | +0.0% |

The packaged results do not substantiate a repeatable advantage on the target R5 II files. In six exploratory series the aligned prefix won 12 of 15 R5 II comparisons (median change −3.7%) and three of six G5 X II comparisons. In the single-change import screen the R5 II improved in four of six cases. An eight-bit short-code table, paired symbols and early zero handling did not yield consistent gains. The prototype improvements were insufficient to promote a production codec change.

## Verification

- A byte comparison of the complete PGM and PPM dumps from the [13 originals](../2026-12-15-windowed-import/fingerprints.tsv) matched all 297,843,056 Bayer values against LibRaw and all 840,638,016 RGB16 values against the Java control. These comparisons used the experimental reader. We checked all 13 final RGB16 PPM digests again against the same SHA-256 values. The final sensor path is the control path. Timed runs computed full-output FNV-1a checks outside the timer.
- Across all 999 [R5 II frames by jjjsood](https://huggingface.co/datasets/jjjsood/focus-stack-sample) (CC BY 4.0), Java `Arrays.mismatch` compared 19,194,610,176 sensor values from the experimental and control class loaders without finding a difference. Use the [pinned fetcher](../../../scripts/fetch_focus_stack.py) for the originals. The sweep compared the two Java readers. Three of these frames also appear in the LibRaw byte check.
- The [32 region and orientation checks](../2026-12-15-windowed-import/README.md#verification-and-reproduction) matched complete Java renders. On one logical CPU Java 21 reproduced the eight Java 25 fingerprints. Tests also cover all 256 initial bytes in single- and multi-column detail rows, and a final one-block batch against a scalar sampler.

## Reproduction

Use the [previous panel's build and invocation commands](../2026-12-15-windowed-import/README.md#verification-and-reproduction) with the revisions above. The host was Linux x86-64 on AMD EPYC 9V74, OpenJDK 25.0.5 with the Vector API, Serial GC, a 24–768 MiB heap and four processors. The C client used the same prebuilt LibRaw 0.22.3. No decoded image is cached. File data and runtimes are warm. Startup, explicit Java collection between iterations and checksums are outside the timer. Other jobs shared the host on separate CPU sets. All data describe these recordings and this configuration.

The shared-host panel timed 588 imports on CPUs 0–3. Initial RGB16 file order was G5 RAW, G5 IQ3 ending 02, EOS R low ISO, R5 II 499. Native order was G5 RAW, EOS R, R5 II 499, G5 IQ3. Rotate left by the zero-based round index. Start with control/candidate/LibRaw, LibRaw/candidate/control and candidate/LibRaw/control respectively. Insert the full-plane reader at `(round + original file index) % 4` for RGB16. Reverse each order for odd original file indices. The additional 36 processes in [repeats.tsv](repeats.tsv) timed 324 imports separately.

For the final [RGB16 series](final-imports.tsv) use the same three orders on CPUs 0–3, substitute the final JARs for the experimental ones and omit the full-plane reader. These 36 processes timed 252 imports. For the [native checks](serial.tsv), run the R5 II, G5 IQ3 and EOS R in order. Insert LibRaw at indices 0, 1 and 2 respectively in the control/experimental pair. Reverse both orders for the second run. Each process used eight warmups and eleven timed reads. Both series ran without other local benchmark or build jobs. In the native series the control JARs stand in for the final native reader because the final change affects only optical correction.

Compile the [paired probe](../../../scripts/benchmarks/paired-stages/PairedStages.java) into an empty class directory with the [existing row replay](../../../scripts/benchmarks/detail-rows/DetailRows.java). Put each revision's six CR3 JARs and SLF4J API in a separate directory. Set `control` and `candidate` to those directories. For detail measurements use the experimental commit as candidate. Its optical code is identical to the final version. For `file` use a profiled original for optics and a C-RAW for details.

```bash
mkdir -p paired
javac --release 21 -Xlint:all -Werror -cp "$control/*" -d paired \
  scripts/benchmarks/{paired-stages/PairedStages,detail-rows/DetailRows}.java
opts=(-Xms128m -XX:+UseSerialGC --add-modules=jdk.incubator.vector -cp "paired:$control/*")
taskset -c 5-8 java "${opts[@]}" -Xmx2500m -XX:ActiveProcessorCount=4 \
  PairedStages optics "$file" 6 16 "$candidate" "$control"
taskset -c 4 java "${opts[@]}" -Xmx512m -XX:ActiveProcessorCount=1 \
  PairedStages details "$file" 12 30 "$candidate" "$control"
```

Swap the last two arguments to reverse the starting order. For the detail series use frames 000, 499, 998, then G5 IQ3. Reverse file order for the second run. Repeat with the sequence rotated left by one, two and three places respectively. In the TSV, `check` and `rev` denote the initial pair, `run2` to `run7` the remaining six processes per file. Within each JVM the pair order cycles AB, BA, BA, AB. Each `OBS` reports the round, arm (0 for the first directory), elapsed nanoseconds and CPU nanoseconds. Optics restores a predeveloped image outside timing, records process CPU and checks the final array hash. Details records calling-thread CPU and verifies every coefficient and exact end-of-row bit position with SHA-256.

The [prototype series](replays.tsv) retain the two relevant arms from each exploratory run. For more than two arms rotate left once per round and reverse the index mapping after each cycle. `cmp2` and `t4` are the paired prototype runs in the tables. The [single-change screens](isolated-changes.tsv) place just the indicated override before the control JARs. They used 6 warmups and 7 imports for the scheduler, 8 warmups and 11 imports for the prefix. All headline measurements use packaged modules. The 13-file hashes come from the earlier comparison. We verified each input digest again.
