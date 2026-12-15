# C-RAW detail rows, bit positions and import time

**PERF2 — supported for the measured inputs.** [Issue #500](https://github.com/carstenartur/Photographer/issues/500) fixes the control, input panel and checks. Compare [8925848](https://github.com/carstenartur/Photographer/tree/8925848923fd18738b015f047843468d59e78026) with [5ce7a14](https://github.com/carstenartur/Photographer/commit/5ce7a149676a6194e0a7d035e53a9b68873edf7e). Both arms use the same camera profiles and format rules.

The candidate keeps a left-aligned word and its unread bit count local while decoding complete ordinary symbols. A 16 KiB table combines the first six bits after an optional guard, the current Rice width and the above-right width. The cursor returns to the bounded reader at a run, an escape, an incomplete word or a row boundary. The run index and Rice width carry across rows. The comparison measures this whole change. During development, local consumption alone varied by run order and removing branches with extra arithmetic slowed the R5. The final comparison uses fresh forks.

## Results

The following pairs always show baseline → candidate. The column heading indicates which process ran first. Each value is a median. [All trials and CPU, allocation and RSS measurements](measurements.tsv) · [Input and output fingerprints](fingerprints.tsv)

| Phase | Input | Baseline first | Candidate first |
|---|---|---:|---:|
| Detail rows | R5 Mark II, frame 000 | 167.86 → 133.43 ms (-20.5%) | 161.48 → 129.69 ms (-19.7%) |
| Detail rows | R5 Mark II, frame 499 | 178.62 → 142.76 ms (-20.1%) | 167.43 → 130.68 ms (-22.0%) |
| Detail rows | R5 Mark II, frame 998 | 162.31 → 122.90 ms (-24.3%) | 174.20 → 129.51 ms (-25.7%) |
| Detail rows | G5 X Mark II | 116.18 → 90.39 ms (-22.2%) | 110.68 → 82.67 ms (-25.3%) |
| Sensor | R5 Mark II, three files | 287.24 → 242.99 ms (-15.4%) | 277.54 → 239.24 ms (-13.8%) |
| Sensor | G5 X Mark II | 167.11 → 145.21 ms (-13.1%) | 161.60 → 140.73 ms (-12.9%) |
| RGB16 | R5 Mark II, three files | 196.65 → 179.62 ms (-8.7%) | 232.67 → 208.55 ms (-10.4%) |
| RGB16 | G5 X Mark II | 840.64 → 679.19 ms (-19.2%) | 822.00 → 685.56 ms (-16.6%) |
| Adaptive fusion + PNG | R5 Mark II, 65 files | 12.13 → 11.49 s (-5.2%) | 11.51 → 11.10 s (-3.6%) |

The G5 X Mark II uses two V1 tiles and the R5 Mark II uses a single adaptive V2 tile. The RGB16 import uses automatic parallelism on four processors. The sensor import uses one worker. Compare revisions within a row. These timings cover two camera profiles on one Linux host. The full-stack change is smaller because colour development, registration, blending and PNG encoding also take time.

The row reader allocates the same number of bytes per warm pass. In the 65-frame replay, the median cumulative allocation changed from about 737.3 to 737.4 MiB. Peak process RSS went from 1,158 to 1,158 MiB in the first pair and 1,148 to 1,157 MiB in the second. There is no demonstrated memory saving. Process CPU time fell from 57.96 to 55.65 s and from 54.51 to 51.96 s.

## Correctness

- For 180 subbands and 95,252 physical rows, the SHA-256 digests match. Each digest includes the exact number of bits consumed since the start of the subband after each row (big-endian 64-bit), followed by every signed coefficient of that row (big-endian 32-bit). This includes coded halo columns. For V2 this precedes adaptive expansion.
- Full-frame sensor and default RGB16 FNV-1a fingerprints match in all timed imports. The two G5 originals ending in `02` and `03` also reproduce the independent native PGM SHA-256 values in [CrawSensorIT](../../../canon-cr3-research/src/test/java/com/photographer/focusstack/cr3/research/CrawSensorIT.java). This covers 41,789,440 Bayer samples. To check a sensor dump against those fixed hashes, use the [RG5 header](../../../canon-cr3-research/src/test/java/com/photographer/focusstack/cr3/research/FullSensorDecodeIT.java) `P5 5632 3710 65535\n` with the original big-endian sample bytes. The R5 comparison uses the unmodified reader as its control.
- Each of 16 complete merges including warmups used all 65 RAW frames, adjusted ten and produced PNG SHA-256 `97b155b14d386cfead34f87c345ed3f627935abcb00cca4cc5b7526e2f457caf`.
- The candidate tests compare all 16,384 table entries with scalar adaptation, check separate flag and remainder reads, exercise an escaped literal followed by ordinary codes and truncate that input at every byte. They also cover invalid quotients, coefficient overflow, complete zero runs and reused output arrays.

## Repeat the measurements

Use OpenJDK 25.0.5. The host exposed nine AMD EPYC 9V74 processors. Prepare the R5 files using the [65-frame instructions](../../focus-benchmark.md#reproduce-the-canon-experiment). The source is [Focus Stack Sample by jjjsood](https://huggingface.co/datasets/jjjsood/focus-stack-sample), CC BY 4.0, revision `0f8256edf2d2e3f1f1ea162f78a8bca36eb6915c`. The G5 input is under `canon-cr3-imageio/src/test/resources/samples/research`. The ledger records project sources SRC-007, SRC-014 and SRC-022. The only decoder implementation inputs were project code and project measurements.

Build the [import probe](../../../scripts/benchmarks/README.md#java-probe) once with the baseline codec. Compile just the two candidate classes into an isolated directory and put it first on the classpath. The timed overlay and the linked candidate have the same decoding bytecode. The final table factory is package-visible for exhaustive testing. Set `CANDIDATE` to the candidate checkout and `REPLAY` to the directory containing [DetailRows.java](../../../scripts/benchmarks/detail-rows/DetailRows.java).

```bash
mvn -B -Pbenchmarks -pl canon-cr3-benchmark -am -DskipTests package
jar=canon-cr3-benchmark/target/benchmarks.jar
src=canon-cr3-codec/src/main/java/com/photographer/focusstack/cr3/raw/codec
classes=$(mktemp -d)
javac --release 21 -cp "$jar" -d "$classes/probe" "$REPLAY/DetailRows.java"
javac --release 21 -g -parameters -cp "$jar" -d "$classes/row" \
    "$CANDIDATE/$src"/{BitReader,CrxWaveletDetail}.java

input="$CACHE/raw/frame_000.CR3"
for arm in base row row base; do
    cp="$classes/$arm:$classes/probe:$jar"
    java -Xms128m -Xmx512m -XX:+UseSerialGC -cp "$cp" \
        com.photographer.focusstack.cr3.raw.codec.DetailRows "$input" 6 9
done
```

Repeat for each input. The probe reads the directory and computes the row fingerprint outside timing. A timed iteration reopens all nine detail bands per plane from memory and decodes each one completely on the calling thread. Each `ROW` line gives elapsed ns, thread CPU ns, allocated bytes and a control sum. No process RSS measurement was taken for this phase.

For the camera comparisons, use the same classpath order and run the following command separately for each arm. Rotate the three R5 inputs in order. For the G5, supply only its single input. Use `--mode default --workers 0` for the default ImageIO comparison.

```bash
java -Xms64m -Xmx1g -XX:ActiveProcessorCount=4 -XX:+UseSerialGC \
    --add-modules=jdk.incubator.vector -Djava.awt.headless=true -cp "$cp" \
    com.photographer.focusstack.cr3.benchmark.Cr3ImportProbe \
    --input "$CACHE/raw/frame_000.CR3" --input "$CACHE/raw/frame_499.CR3" \
    --input "$CACHE/raw/frame_998.CR3" --mode sensor --workers 1 \
    --warmup 6 --iterations 9 --gc-between --checksum
```

For the application comparison, use [the same application revision](https://github.com/carstenartur/Photographer/tree/0e4cfb6e016ae251956a378c2adaeaead2580882) in both arms. Run the [full RAW replay](../../focus-benchmark.md#replay-a-full-raw-stack) with a 1 GiB heap, nine processors, a 768 MiB decode budget and the vector module. Replace only the two codec sources in the candidate checkout. Include the Java 25 codec and processing classes in both forks. Each fork uses one warmup and three measured merges. Check `vectorBlend`, `pngSha256`, frame count and adjustment count before comparing medians.
