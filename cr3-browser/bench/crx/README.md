# CRX streaming band calibration

The Java RGB16 low-memory image assembly uses 128 output rows per callback.
The JavaScript forward path defaults to 64 rows. Applications can set their
own band height with Java decodeRgb16Strips or JavaScript decodeCR3Rows.
Neither decoder needs Regelsuche at runtime.

We used the G5 X Mark II lossless sample from the ImageIO tests and C-RAW
3506 from [the gallery manifest](../../photos/SOURCES.txt). Each process
discards one warm-up per file, then tries five sizes twice in reversed order.
The recorded fields are runtime, filename, rows, elapsed milliseconds and
checksum. Java checks every 64th green sample per row with CRC32. Node hashes
all RGB16 output with SHA-256. Both check every run against the warm-up.
Times include opening, development and checksums. Compare sizes within one
runtime only.

| Mean ms | 8 | 16 | 32 | 64 | 128 |
| --- | ---: | ---: | ---: | ---: | ---: |
| Java lossless | 13821 | 10607 | 7401 | 6326 | 6902 |
| Java C-RAW | 5931 | 6083 | 5672 | 5672 | 5605 |
| Node lossless | 4415 | 3663 | 3540 | 4231 | 3586 |
| Node C-RAW | 3219 | 2982 | 3051 | 3138 | 3016 |

BandFit divides elapsed times by the mean for each capture and runtime.
Regelsuche 0.5.5 fits a constant plus terms proportional to rows and
1/rows to model working-set cost and per-band overhead. The minimum over
the five candidates gives the defaults above. These estimates differ from
individual observed minima. Two passes on a shared host and one camera
cannot establish a universal optimum or a performance advantage over LibRaw.

## Reproduce from the repository root

Use JDK 25 and Node 24. Build cr3-core with dependencies and the browser
WASM first. Set CP to the core runtime classpath, including SLF4J, and
CRAW to the downloaded 3506.cr3. To refit only, skip the first block and
use the checked-in timings.txt.

```sh
D=cr3-browser/bench/crx
S=canon-cr3-imageio/src/test/resources/samples/sample.cr3
out=$(mktemp -d)
javac -cp "$CP" -d "$out" "$D/Bands.java"
java -XX:ActiveProcessorCount=2 -XX:+UseSerialGC -Xmx96m -cp "$out:$CP" Bands "$S" "$CRAW" > "$out/timings.txt"
node --max-old-space-size=96 "$D/bands.mjs" "$S" "$CRAW" >> "$out/timings.txt"
```

```sh
D=cr3-browser/bench/crx
mvn dependency:get -Dartifact=io.github.carstenartur:regelsuche-math-algorithms:0.5.5
JAR=$HOME/.m2/repository/io/github/carstenartur/regelsuche-math-algorithms/0.5.5/regelsuche-math-algorithms-0.5.5.jar
out=${out:-$(mktemp -d)}
javac -cp "$JAR" -d "$out" "$D/BandFit.java"
java -cp "$out:$JAR" de.regelsuche.math.algorithms.scientific.BandFit "$D/timings.txt"
```

Pass "$out/timings.txt" as the last argument to fit fresh measurements.

## Full RGB16 process comparison on Linux

This separate probe reopens each file four times in the same process, discards
the first duration and reports the median and all three remaining durations
in milliseconds. Peak RSS in MiB includes warm-up, runtime and output.
Each file and engine gets its own process. Keep the machine idle and check
the individual times before drawing conclusions.

Java explicitly selects LOW_MEMORY. Node uses the single-worker full decoder.
Both use their camera rendering defaults. The shared native probe requests
LibRaw linear RGB16 with camera white balance, bilinear interpolation and
no automatic brightness or rotation. Cropping, tone and optical corrections
differ. This measures application costs for these configurations. For
the normal ImageIO path and worker comparisons see the
[import benchmark](../../../scripts/benchmarks/compare_imports.py).

From the repository root with CP, S, CRAW, D and out as above, and LibRaw
development headers installed, run the following commands.

```sh
c++ -O3 "$D/../cr2/compare.cpp" -lraw -o "$out/compare"
javac -cp "$CP" -d "$out" "$D/Full.java"
export OMP_NUM_THREADS=2 MALLOC_ARENA_MAX=2
export JAVA_TOOL_OPTIONS="-XX:ActiveProcessorCount=2 -XX:+UseSerialGC -Xms12m"
LIBRAW_BENCH="$out/compare" CP="$out:$CP" python3 "$D/full.py" "$S" "$CRAW"
```

## Lens correction

Run BandFit with optics.txt in place of timings.txt. Each row gives the
runtime, case, block size, elapsed milliseconds and output checksum.
The Regelsuche 0.5.5 fit selects among the measured sizes. For Java 25,
the two synthetic 2016 × 1344 radial profiles each ran 12 measured iterations
per size. Both profiles were fastest at 28, so we kept 28 despite the
prediction of 26. For Node with four workers, each uncapped strip size
had one warmup and two measured full imports per photo. The fit picked
128 row pairs. The reusable import sweep below supersedes this setting. These
short sweeps guide parameter selection only. Use compare_imports.py for
end-to-end comparisons with the previous revision and LibRaw.

With large lens displacements the ring halo alone can exceed the compressed
input. An eight-pair fallback increased full import time on both G5 X captures
by 12–13% on the matched runner. Use 32 pairs in that case, the fastest
measured size for sample.cr3. Smaller explicit requests remain valid.

## Java full-image sensor window

Run BandFit with `java-window.txt` to fit the sensor band height for the
direct RGB16 destination. With four processors the Regelsuche 0.5.5 fit
selected 256 from 64, 128, 192 and 256. The G5 X and EOS R have different
individual minima. This small, noisy calibration is independent of the
end-to-end comparison. The fit is valid only on the sampled grid.

The input contains median milliseconds and a checksum of the three
destination banks. The sweep used Java 25 with Serial GC, a 420 MiB heap,
one warmup, a fresh decoder per import and collection before each timed
read to keep the planner at four workers. In a temporary build vary
`STREAM_ROWS` in Cr3Decoder and use cameraRendered() with LOW_MEMORY.
After warming up at 192, measure 128, 64, 256, 192, two non-overlapped
192 controls, then 192, 256, 64, 128. Overlap at 192 measured 1504 vs
1655 ms for sample.cr3 and 2654 vs 2420 ms for eosr-iso-low.cr3.
Only overlapped samples enter the fit. Use the separate
[streaming benchmark](../../../scripts/benchmarks/README.md#java-streaming-and-destination-reuse)
for sustained imports without forced collection.

### Reusable camera RGB16 imports

Run the same Regelsuche 0.5.5 BandFit command with `reuse.txt`. Column
three is the work unit (Java blocks per claim at a fixed 56-row strip,
Node mirrored row pairs per band). Column four is median elapsed ms on
a local four-worker sweep, excluding output checks. Java used three
warmups and two observations per setting in a shared JVM, Node one warmup
and four observations per process in each direction. Both reopen the
file and reuse the RGB16 destination. The earlier sweep selected 2 and 96 for those settings.
For full sRGB16, run BandFit with `camera-srgb.txt`. The columns contain
engine, capture, block side (Java ImageIO) or band height (Node file),
and median process CPU milliseconds after three warmups. Three full reads
per setting used four available processors, including the final transfer.
The fitted minima were 28 and 48 respectively. The sweep selects candidates only.

For independent verification use `compare_imports.py` with the two
benchmark jars, native executable and
`--reuse-control control/cr3-browser/target/npm/index.js`. Each arm runs
in its own process. Compare Java FAST and Node file imports with their
own previous output hashes and with LibRaw quality 0, sRGB, 16 bits.
The javaCamera arm uses the npm camera calibration in sensor orientation.
Its full sRGB16 checksum must match npm. The probe includes an in-place
transfer for older npm controls that only provide linear codes. The head
arm keeps the original ImageIO pipeline. LibRaw has its own crop, tone
and lens processing. Include destination storage
in peak RSS, exclude checksums from timing and check each capture and
round separately. A green correctness check alone says nothing about
the 0.80 elapsed and strictly below 1.00 RSS thresholds.

### Linear camera comparison

The initial Java 25 vector experiment compared the existing four-site
interpolator with contiguous reflected quartets. The extra lane handling
did not consistently beat scalar sampling. Processing all three full
channel rings together also increased storage. Keep the planar rolling
window and reuse it across channels. The browser camera mode rounds the
shaded taps to float before interpolation to match Wasm.

Run BandFit with `linear.txt` for the linear optical block sweep. The fields
are engine, capture, square block side and median process CPU milliseconds.
The sweep used three warmups and three observations at each side with
two blocks per strip. The fit selected 26 inside the 32-pixel patch.
These measurements used Java calibration before aligning the pedestal
and float taps. Verify the resulting pipeline independently.

After staging npm and building the benchmark jar on Linux, run

```sh
python3 scripts/benchmarks/compare_linear.py canon-cr3-benchmark/target/benchmarks.jar
```

This alternates Java and Node in fresh processes. Both open the input
each time, warm up on the same frame and reuse one destination. Report
the largest per-round median elapsed ratio and largest peak RSS ratio.
For exact equality require matching hashes and compare the entire P6
raster separately. The diagnostic reports per-channel maxima, MSE, PSNR,
RMSE below 10% and above 90% of the npm RGB peak, mean absolute error
of R-G and B-G differences, and of horizontal gradients. The timings
exclude dumps and quality checks. Speed and RSS are reported independently
of the correctness gate.

### sRGB16 transfer

Use BandFit with `srgb.txt`. Column two is the exponent applied to uniform
random inputs (1, 2 or 4), column three the number of segments per binary
exponent, and column four the median thread CPU time in milliseconds per
500,000 encodes. The Java 25 sweep used Random(407) for each distribution,
six warmups and fourteen measured passes in alternating order. Regelsuche
selected 2,048 segments for a fixed-point secant approximation. In this sweep the old encoder took 3.032, 3.064
and 3.597 ms respectively. The [complete import comparison](https://github.com/carstenartur/Photographer/actions/runs/50842208364)
showed 11.2% and 3.1% longer import times on two of the three inputs.
The production encoder therefore retains its exact boundary lookup.
Use the full ImageIO comparison for import times and compare_reflections.py
for per-import allocation with EXIF orientations 2–4.

### Parallel Blob input

Run BandFit with `blob-srgb.txt` to fit the copy size in KiB. Each row gives
the runtime, capture, slice size and median process CPU milliseconds for
three complete sRGB16 imports following three warmups per capture. The Node 24
sweep used four workers and file-backed Blobs with fresh output arrays.
SHA-256 of every RGB16 result matched the warmup for its capture.
Regelsuche selected 4096 KiB across the three inputs. Individual minima
varied, so this is a bound on each temporary copy, not a universal optimum.
The ArrayBuffer and Node file benchmarks report their own peak RSS separately.

### Lossless plane checkpoints for fresh RGB16 output

Run BandFit with `lossless-chunks.txt`. Columns give engine, capture, physical
Bayer rows per chunk and median process CPU milliseconds. Node 24 reopened
each file with four workers, an ArrayBuffer input, sRGB transfer and a new
destination. After three warmups each size ran three times in ascending,
descending and mixed order. Every result matched the full SHA-256 for its
capture. Regelsuche selected 512 rows on aggregate. The decoder takes the
largest tested size up to that limit that fits before the first plane,
allowing for two predictor rows and per-plane state. The minimum of 100 rows
also fits two 48-row render strips plus their halos. If the prefix is too
small, scratch follows the input. Check elapsed time and peak RSS separately.
