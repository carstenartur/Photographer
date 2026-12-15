# RAW entropy decoding after adaptive fusion

The [65-frame replay](../../focus-benchmark.md#vector-weights-and-colour-accumulation) uses three-level C-RAW. A separate Java Flight Recorder profile of a complete merge attributed 14.2% of Java samples to `CrxEntropyState.readRunLength` and 10.3% to `CrxWaveletDetail.read`. These are sampled method locations in one fork including warmup. Inlining affects attribution and parallel work overlaps, so these percentages cannot predict wall-time savings.

The trial changes one operation at a time against the [8925848 codec](https://github.com/carstenartur/Photographer/tree/8925848923fd18738b015f047843468d59e78026/canon-cr3-codec). A candidate needs identical outputs and a repeatable reduction in both run orders before a production change merits consideration. Each of the [66 forks](forks.tsv) used fresh JVM state. The 444 measured reads covered ten originals and 16 distinct input and output combinations, all with stable fingerprints. The [fingerprints](fingerprints.tsv) bind original SHA-256 values to full-image FNV-1a checksums over the sample bytes. The comparisons test agreement with the existing decoder.

## C-RAW

The table gives the percentage change in median sensor import time relative to the baseline in each group. Each cell shows forward then reverse order. Negative values are faster. The R5 Mark II group rotates frames 000, 499 and 998 of the [macro sweep](../../focus-benchmark.md#reproduce-the-canon-experiment). The G5 X Mark II group uses the repository's ISO 1600 C-RAW fixture.

| Single change | R5 Mark II | G5 X Mark II |
|---|---:|---:|
| [Read the run terminator and remainder together](../../../scripts/benchmarks/entropy-replay/joint.patch) | +6.3%, −2.6% | +1.0%, +2.3% |
| [Look up short runs using six bits and the run index](../../../scripts/benchmarks/entropy-replay/prefix.patch) | +3.8%, +5.4% | +2.2%, +6.8% |
| [Refill the bit buffer below 16 available bits](../../../scripts/benchmarks/entropy-replay/refill.patch) | +1.4%, −2.0% | +7.2%, −0.9% |
| [Use an extra history byte to mark the right boundary](../../../scripts/benchmarks/entropy-replay/sentinel.patch) | +2.1%, +17.3% | +7.5%, +32.8% |

The four variants above failed to improve both orders. The run table adds a dependent memory access even when a run ends at the first flag. The [earlier run counts](../../cr3/detail-entropy-2026-11-24/README.md) show how common short flag sequences are.

### Interruptions of zero runs

A separate [counter](../../../scripts/benchmarks/entropy-replay/count.patch) measured the first residual after each run that ends inside the row. The last four columns count such interruptions. Each original was read twice, in separate processes, with identical totals and sensor fingerprints. The counters were absent from the timing comparisons.

| Frame | Detail sites | Runs | Interrupted | k ≤ 1 | k = 0 | Run length 1 | k = 0 and coded value 0 |
|---|---:|---:|---:|---:|---:|---:|---:|
| R5 Mark II 000 | 18,912,768 | 422,775 | 422,539 | 422,075 | 412,590 | 207,940 | 171,981 |
| R5 Mark II 499 | 18,912,768 | 403,280 | 403,047 | 402,597 | 393,056 | 200,125 | 163,058 |
| R5 Mark II 998 | 18,912,768 | 376,550 | 376,324 | 375,852 | 365,754 | 190,138 | 149,819 |
| G5 X Mark II | 20,600,532 | 109,617 | 89,701 | 26,008 | 13,140 | 6,554 | 2,760 |

For the R5, 97.2–97.6% of interruptions have zero remainder bits, compared with 14.6% on the G5. The [zero-width shortcut](../../../scripts/benchmarks/entropy-replay/zero.patch) consumes a buffered unary code directly in this case. It delegates incomplete codes, escapes and other widths to the existing detail reader. These are counts of interruptions, which represent only a fraction of all detail sites.

The R5 sensor median changed by −2.6% in the forward run and +1.7% in reverse. On the G5 it changed by +0.6% and −3.9%. Even on the R5, the special case reaches only about 2% of detail sites. The next comparison should isolate whole rows with fixed inputs and measure run decoding, history updates and coefficient writes together. The individual shortcuts did not produce a repeatable improvement.

## Lossless RAW

The [direct arithmetic variant](../../../scripts/benchmarks/entropy-replay/direct.patch) applies the existing detail-reader identity to ordinary prediction residuals. Extracting the whole buffered word yields the terminating one followed by the remainder, so the value is `(q − 1) × 2^k + (2^k + remainder)`. The escape and incomplete-code paths stay unchanged. [RiceProof](../../../scripts/benchmarks/entropy-replay/RiceProof.java) checked all 2,686,935 ordinary combinations of widths 0–15, quotients 0–40 and remainders, including the next bit position. All six variants passed the same 39 focused bitstream, state, wavelet and decoder tests.

The first two G5 originals took 231.20 → 206.40 ms and 237.09 → 206.87 ms in single-worker sensor mode. The EOS R low-ISO input changed from 354.38 → 344.71 ms and 333.61 → 350.28 ms. The follow-up rotates three originals per camera and includes the ordinary `ImageIO.read(File)` RGB16 path.

| Camera, mode | Forward, baseline → direct | Reverse, baseline → direct | Change in median CPU time |
|---|---:|---:|---:|
| G5 X Mark II, sensor | 235.68 → 208.82 ms (-11.4%) | 223.67 → 208.54 ms (-6.8%) | -4.2%, -4.3% |
| G5 X Mark II, RGB16 | 583.01 → 599.30 ms (+2.8%) | 605.02 → 630.43 ms (+4.2%) | +3.6%, -1.0% |
| EOS R, sensor | 364.20 → 342.57 ms (-5.9%) | 347.22 → 361.90 ms (+4.2%) | -5.4%, +5.7% |
| EOS R, RGB16 | 1115.72 → 1124.53 ms (+0.8%) | 1069.56 → 1019.48 ms (-4.7%) | +0.8%, -3.4% |

Keep the production reader unchanged. The G5 sensor improvement repeated, but both complete G5 imports were slower with direct arithmetic. On the EOS R the order changed the sign of both comparisons. A follow-up should compare the same worker counts in sensor and RGB16 modes and isolate prediction from demosaicing before making an output-specific choice. The measured lossless gain cannot explain the R5 C-RAW stack timing.

## Reproduce the comparison

Use OpenJDK 25.0.5 with the vector module. The local host was an AMD EPYC 9V74 running Linux. Use the [Java import probe](../../../scripts/benchmarks/README.md#java-probe) and the original files listed in the [fingerprints](fingerprints.tsv). The G5 C-RAW file lives in the samples' `research` subdirectory. The public R5 files come from the pinned CC BY 4.0 [Focus Stack Sample by jjjsood](https://huggingface.co/datasets/jjjsood/focus-stack-sample).

Build the benchmark once. The example creates an isolated class directory for the candidate. Start each candidate with a fresh temporary directory. Use the unmodified benchmark alone for the baseline.

```bash
mvn -B -Pbenchmarks -pl canon-cr3-benchmark -am -DskipTests package
cp=canon-cr3-benchmark/target/benchmarks.jar
experiment=scripts/benchmarks/entropy-replay
source_dir=canon-cr3-codec/src/main/java/com/photographer/focusstack/cr3/raw/codec
classes=$(mktemp -d)
mkdir -p "$classes/$source_dir"
cp "$source_dir"/{BitReader,CrxEntropyState,CrxWaveletDetail}.java "$classes/$source_dir"
patch -s -d "$classes" -p1 < "$experiment/direct.patch"
javac --release 21 -cp "$cp" -d "$classes" "$classes/$source_dir/BitReader.java" "$experiment/RiceProof.java"
java -cp "$classes:$cp" com.photographer.focusstack.cr3.raw.codec.RiceProof

samples=canon-cr3-imageio/src/test/resources/samples
java -Xms64m -Xmx1g -XX:+UseSerialGC -XX:ActiveProcessorCount=4 \
  --add-modules=jdk.incubator.vector -Djava.awt.headless=true -cp "$classes:$cp" \
  com.photographer.focusstack.cr3.benchmark.Cr3ImportProbe \
  --input "$samples/sample.cr3" --input "$samples/sample-wide.cr3" --input "$samples/sample-iso-high.cr3" \
  --mode default --workers 0 --warmup 6 --iterations 9 --gc-between --checksum
```

For the other overlays, compile the Java files named in their patch headers. The five timed C-RAW variants and the counting patch are independent. Apply each to the baseline on its own. Follow the row order within each group in `forks.tsv`, with `std` identifying the original. Groups 01–08 and 11–12 used nine available processors, four warmup reads and six timed reads, always with `--mode sensor --workers 1`. Groups 09 and 10 used four available processors, six warmups and nine reads. They include both single-worker sensor reads and the default mode above.

For the interruption counts apply only `count.patch`, compile its detail reader, and run each input separately with `-XX:ActiveProcessorCount=1` and `--mode sensor --workers 1 --warmup 0 --iterations 1 --checksum`. The `DETAIL` line follows the column order of the count table. Explicit GC and checksum calculation occur outside each timed interval.

- `r5` and `gc` identify the C-RAW groups above.
- `g5` rotates `sample.cr3` and `sample-wide.cr3`. The first four groups also ran these as lossless controls. The detail-only changes never execute on that layout, so timing differences there illustrate process noise.
- `eos` uses `eosr-iso-low.cr3`.
- `gx` uses the three G5 files in the command. `er` rotates the EOS R low, mid and high ISO originals in that order.
