# Complete CR3 import probes

These tools measure a fresh file import into an owned image. The Java probe uses
the project's public ImageIO/decoder interfaces. The C probe is a standalone
black-box client of the documented LibRaw C API. It adds no native dependency
to Photographer or its Fiji importer.

For an isolated comparison of two Java builds, use the
[paired optical and detail probe](paired-stages/PairedStages.java).
Its [build and run instructions](../../docs/cr3-results/2026-12-15-balanced-import/README.md#reproduction) specify
the input modes and what each stopwatch includes.

The [QA and performance evidence](../../docs/cr3/performance-2026-11-19/README.md)
records input and tool hashes, complete output comparisons, measurement settings,
and results. Keep the exact measured harness version when reproducing a recorded
run. Later argument/provider guards are distinguished from those frozen sources.

## Fresh sRGB16 runtime profiles

Run the [paired comparison](compare_srgb16.py) on Linux with the benchmark
JAR and the LibRaw executable as the first two arguments. Use separate
output directories for the three runs.

| Arguments | Java heap (initial / maximum) | Collection policy | glibc mmap threshold |
| --- | --- | --- | --- |
| `--output target/srgb16` | 64 MiB / 1 GiB | JVM default | inherited |
| `--compact --output target/srgb16/compact` | 64 MiB / 224 MiB | JVM default | 128 KiB |
| `--g1 --output target/srgb16/g1` | 256 MiB / 1 GiB | G1 with fixed 80% initiating heap occupancy | 128 KiB |

The G1 profile sets `-XX:+UseG1GC -XX:-G1UseAdaptiveIHOP -XX:InitiatingHeapOccupancyPercent=80`.
The initial heap can accommodate the three large RGB16 planes of each fixture.
G1 can reclaim previous planes on subsequent large allocations. The 1 GiB
maximum leaves room for larger images. Actual peak RSS depends on the collector,
image size and other live objects. These flags are an experiment for dedicated
import processes and affect the entire JVM. The library leaves JVM settings alone.

The glibc setting applies to every process including LibRaw. All profiles use
four workers, fresh destinations, five paired rounds, five warmups and seven
measured imports per round. No profile requests GC between imports. The report
checks each path against LibRaw in the same profile and round. A completed
workflow can still report missed time or memory targets.

## Java probe

Build with the project's normal build JDK:

```bash
mvn -DskipTests -Pbenchmarks -pl canon-cr3-benchmark -am package
java -Xms24m -Xmx768m -XX:+UseSerialGC -XX:ActiveProcessorCount=4 \
  -cp canon-cr3-benchmark/target/benchmarks.jar \
  com.photographer.focusstack.cr3.benchmark.Cr3ImportProbe \
  --input canon-cr3-imageio/src/test/resources/samples/sample.cr3 \
  --mode rgb16 --warmup 3 --iterations 5 --gc-between
```

Run each configuration in a fresh process when comparing peak RSS. On Linux,
prefix the command with `taskset -c 0-3` to also constrain affinity, using CPU IDs
available on the host. `ActiveProcessorCount` controls the Java worker budget;
affinity constrains where those threads can execute. The probe requires the
HotSpot `com.sun.management` extensions. Linux supplies the reported `VmHWM`;
otherwise that field is `-1`.

The benchmark module is compiled for the build JDK (25). To run this standalone
helper on Java 21, compile its source separately with JDK 25's `javac --release 21`
against the benchmark JAR, and put the resulting class directory before that
JAR on the runtime classpath. The production CR3 modules themselves target Java
21. Recorded Java 25 and Java 21 runs identify their respective helper hashes.

| Mode | Public import and output |
| --- | --- |
| `default` | Actual `ImageIO.read(File)` with automatic options: RGB16 since 0.1.9; current development includes supported lens and tone profiles |
| `rgb8` | Explicit ImageIO processing options; RGB8 |
| `rgb16` | Explicit ImageIO processing options; three unsigned-short sRGB bands |
| `rgb16camera` | Explicit `cameraRendered()` RGB16 factory; selects the configurable renderer explicitly |
| `rgb16neutral` | RGB16 with optical profiles and photographic tone explicitly disabled; useful for reproducing the earlier neutral rendering |
| `rgb16linear` | Neutral RGB16 with linear transfer; optical profiles and photographic tone explicitly disabled |
| `sensor` | ImageIO, uncropped native unsigned-short Bayer image |
| `sensor-path` | Direct `Cr3Decoder` file input, uncropped native Bayer image |

To reproduce the historical [neutral-versus-profile camera-rendering timings](../../docs/cr3/camera-rendering.md#historical-cost-of-enabling-the-profiles), run the
command above with `--warmup 3 --iterations 4 --gc-between` on `sample-wide.cr3`
and `eosr-iso-low.cr3`. For each capture, run `--mode rgb16neutral` and
`--mode default` in fresh processes, twice per mode, using the same four
CPU cores and the same JDK. The historical report used Java 21. To measure
processing optimizations against the original opt-in implementation, use
`--mode rgb16camera` for both revisions so the workloads are identical. For each mode and capture, calculate the median `total_ms` and
`total_thread_allocated_bytes` in each process, then take the median of those
two values for each metric. Divide the allocation figure by 1,048,576 to obtain MiB.

The [25 November optimization comparison](../../docs/cr3/camera-rendering-performance-2026-11-25/README.md)
uses the same profiled output in both arms: three warmups and five measured
imports in each of two alternating fresh forks, without explicit GC between
imports. Its runner records both Java 21 and Java 25 and compiles one Java 21
probe against the baseline public API for use with both library revisions.

`--workers N` applies to the explicit modes. `default` requires zero (automatic),
because it deliberately uses the ordinary ImageIO call. Use the JVM processor
budget to control that mode. The probe checks the ImageIO provider before its
loop and validates output bands/precision afterward. Use its isolated benchmark
classpath, not an unrelated application's collection of ImageIO plugins.

`--memory-mode AUTO|LOW_MEMORY|FAST` selects the explicit modes' heap policy;
the default is `AUTO`. `--orientation 1` through `--orientation 8` overrides the
camera EXIF orientation for an explicit RGB import. Omit it to retain camera
metadata. Sensor modes reject orientation overrides because their output remains
in sensor coordinates. The `default` mode rejects a nonautomatic memory policy
or any orientation override, so it still measures the actual `ImageIO.read(File)`
call. JSON records `requested_memory_mode` and `orientation_override` (zero when
omitted); these fields do not claim to expose the effective automatic decision.

`--subsample-x N` and `--subsample-y N` set the ImageIO source sampling intervals
in the explicit RGB modes. Both default to one. JSON records the intervals as
`subsample_x` and `subsample_y`. [RGB subsampling measurements](../../docs/cr3/rgb-subsampling-performance.md)

Use `--reuse-destination` with full-resolution `rgb16`, `rgb16camera`, `rgb16neutral`, or `rgb16linear` to benchmark a
caller-owned workspace. The probe allocates an advertised 3 × 16-bit destination before
warmup, passes it through the ImageIO read parameters on each import and verifies that
the reader returns the same object. To measure successive frames, repeat `--input` with
different captures of matching developed dimensions, for example `sample.cr3` and
`sample-wide.cr3` from the sample directory. Each JSON record identifies the file and
whether destination reuse was requested. For comparison, replace `--reuse-destination`
with `--staged-destination` to supply that same preallocated buffer with the reader’s
workspace option disabled. Both report `reuse_destination=true`. The JSON field
`destination_workspace` records which workspace setting was used. Use at least one measured iteration per file
and `--checksum` in a separate run to compare every output sample.

For a controlled comparison of compact rotation with the normal path, run the
following twice in fresh processes, changing `FAST` to `LOW_MEMORY` and keeping
the input, heap, processor budget, JVM and other arguments identical:

```bash
java -Xms24m -Xmx768m -XX:+UseSerialGC -XX:ActiveProcessorCount=4 \
  -cp canon-cr3-benchmark/target/benchmarks.jar \
  com.photographer.focusstack.cr3.benchmark.Cr3ImportProbe \
  --input canon-cr3-imageio/src/test/resources/samples/sample.cr3 \
  --mode rgb16 --memory-mode FAST --orientation 6 \
  --warmup 3 --iterations 5 --gc-between
```

`LOW_MEMORY` emits one `CR3 low-memory:` warning to stderr for every RAW read,
including warmups. Preserve stderr with the measurement. The
[adaptive-memory study](../../docs/cr3/memory-2026-11-19/README.md) separates
constrained-heap success checks from timing and RSS comparisons at equal heap.

Each JSON line is one measured import after the requested warmups. `total_ms`
includes opening, parsing, decoding, development, owned output and input cleanup.
Plugin scanning, provider preflight, optional GC, statistics, hashing and output
serialization are outside that timer. Provider preflight opens the file before
the loop and can warm the cache. An external process timer is required to measure
JVM startup as well. Every warmup and measured iteration decodes a new image.

`total_thread_allocated_bytes` is the HotSpot process-wide Java thread allocation
delta, including threads that finish during the import.
`allocated_bytes` is a delta of allocation counters from live Java threads,
including small instrumentation costs; terminated threads may be missed. It is
not native allocation or peak live heap. `heap_used_bytes` is a snapshot.
`maxrss_kb` is the process-lifetime resident high-water mark, including warmups,
VM, stacks, JIT and allocator retention. `--gc-between` runs explicit GC outside
the timer; retain this setting when comparing recorded runs.

For full correctness checks add `--checksum --dump output.ppm` (or `.pgm` for
sensor output). Full FNV hashes every row-major band value as u8 or canonical
u16le; PNM files use the format's big-endian u16 encoding. The default sampled
hash covers selected complete rows and is only a liveness diagnostic.

## Bounded batch import probe

`Cr3BatchImportProbe` imports a list of files via the ImageIO reader with an
explicit worker budget. It runs at most the specified number of file imports
concurrently and releases each image before taking another file from the queue.
Batch wall time includes scheduling, reading full images and releasing them.
The individual read times start when a file's worker begins its import.

On four available CPUs, compare `1 4`, `2 2` and `4 1` for the same list of
distinct inputs. Supply as many inputs as concurrent imports and start a fresh
JVM for each configuration. For example, given an array `files` of CR3 paths:

```bash
probe=com.photographer.focusstack.cr3.benchmark.Cr3BatchImportProbe
taskset -c 0-3 java -Xms24m -Xmx768m -XX:+UseSerialGC -XX:ActiveProcessorCount=4 \
  -cp canon-cr3-benchmark/target/benchmarks.jar "$probe" 2 2 rgb8 2 3 "${files[@]}"
```

The arguments are concurrent files, decoder workers per file, output mode
(`default`, `rgb8`, `rgb16` or `sensor`), warmup batches, measured batches and file paths.
A worker count of zero uses the decoder's automatic processor-based limit.
Use `1 0 default` to measure successive calls to `ImageIO.read(File)` on distinct
originals. The reader chooses its normal RGB16 output and worker count for each file.
The probe requests GC between batches, outside batch timing. Run a separate
`0 1 --checksum` batch (replacing the warmup and measured counts) to verify the
dimensions, precision and full image fingerprint for each input. Use the
same heap settings and compare output JSON by input filename. The checksum
work in this verification batch is included in its wall time.

The [eight-file batch comparison](../../docs/cr3/batch-import-2026-11-22/README.md)
records throughput, peak process memory and heap-limit behavior for all three
output modes.

## LibRaw C probe

Use matching public headers and a thread-safe LibRaw runtime. The probe checks
that the header and runtime versions agree. The original comparison used
0.21.4. The same probe also supports 0.22.2 and 0.22.3.

With the matching development package installed in standard Linux locations,
build the probe with GCC:

```bash
mkdir -p target
gcc -O2 -std=c11 -Wall -Wextra -Werror \
  scripts/benchmarks/libraw_bench.c -lraw_r -lstdc++ -fopenmp \
  -o target/libraw-bench
target/libraw-bench --version
OMP_NUM_THREADS=4 OMP_THREAD_LIMIT=4 OMP_DYNAMIC=FALSE \
  taskset -c 0-3 target/libraw-bench \
  --input canon-cr3-imageio/src/test/resources/samples/sample.cr3 \
  --mode rgb16 --transfer srgb --quality 0 --wb camera \
  --auto-bright 0 --orientation camera --warmup 3 --iterations 5
```

For an extracted binary package, add its include/library directories and an
appropriate runtime library search path. Pin the package and shared library,
client source, and executable in the comparison manifest. Run `--help` for
the complete argument list and `--selftest` for a small public-API Bayer input.

| Java workload | LibRaw settings |
| --- | --- |
| `sensor` | `--mode sensor` |
| `rgb16linear` | `--mode rgb16 --transfer linear` |
| `rgb16neutral` (earlier `default` before profiled development) | `--mode rgb16 --transfer srgb` |

The Java `default`, `rgb8`, `rgb16` and `rgb16camera` modes include supported
optical and tone profiles. Their workload differs from this unprofiled LibRaw
comparison; use the explicit neutral modes above for that comparison.

Specify the transfer explicitly: the C client's bare `rgb16` default is linear.
Quality 0 requests bilinear demosaicing. Camera WB, no auto brightness and a
similar transfer class do not make the libraries' crop, black-level, color-matrix
or numerical processing policies identical. Compare actual output dimensions.

Each iteration creates a new LibRaw context and includes open, unpack, optional
development, consumer-owned materialization, and context close. Native sensor
output includes a full copy before the context is closed; borrowing the
library-owned mosaic would be a different lifetime contract. RGB uses the
independently owned memory image. Stage timings are retained alongside the total.
Output serialization and checksums occur afterward.

Both clients' full `--checksum` formats agree. Their default sampled algorithms
differ: Java selects complete rows; C selects approximately 64 scalar samples.
Do not compare those sampled hashes as evidence of image equality.

## DNGLab and whole-process comparisons

DNGLab 0.8.0 exposes a native-sensor CLI:

```bash
RAYON_NUM_THREADS=4 taskset -c 0-3 dnglab analyze --raw-pixel input.cr3 > /dev/null
```

This operation includes process startup and PGM serialization. Compare it with
fresh Java/C processes using `--mode sensor --dump /dev/null`, timed externally,
and collect each child's own peak RSS. `/dev/null` removes persistent output I/O
but keeps serialization, buffering and write calls. Keep this table separate
from warmed API imports. Hash complete PGM sample payloads in a separate run:
valid header formatting can differ while every sensor value agrees.

## Compare the Java default with LibRaw

Build the benchmark JAR as above on both revisions and compile the LibRaw client.
Run the three readers consecutively on the same Linux machine using JDK 25.

```bash
python3 scripts/benchmarks/compare_imports.py \
  /path/to/control/benchmarks.jar canon-cr3-benchmark/target/benchmarks.jar target/libraw-bench
```

The **CR3 full import comparison** workflow also runs this panel against a selectable
baseline. Use the same probe version on both revisions. The default experiment rotates
process order across three rounds, with four warmups and five measured reads per
process. Each read opens the file and produces a new image. Reader and JIT startup
are excluded. For first-read timings pass `--warmup 0 --iterations 1`. Set `--workers`
to change the common CPU budget. The output reports medians of process medians,
process CPU time, and peak RSS. The raw records are in `target/imports.jsonl`.

For the common npm panel, run `mvn -B -ntp -f cr3-browser/pom.xml package` first
and append `--npm` to the Python command with Node 24 on PATH. It adds the staged
package with one worker and the largest supported pool within the worker budget
(two or four). The workflow uses two rounds, two warmups and three timed reads
per process for this panel. Node reads the file again inside each timed interval.
Its process RSS includes worker heaps and shared storage. Pass
`--npm-control control/cr3-browser/bench/import.mjs` to include a second
checkout packaged with the same Maven command and worker count. The workflow
does this when the control has the probe. For each process, RSS is the largest
reported high-water mark across all trials. The summary takes the median of
those peaks across rounds. Time savings use LibRaw as the reference. RSS savings
use the respective prior Java or npm build. A negative value means an increase. A zero-warmup first
read includes lazy Wasm initialization and worker startup.

Use `--isolated` separately to study single-image memory demand. This uses Serial GC
with a 128–768 MiB Java heap and requests collection between reads outside the timer.
The normal run uses a 64–1024 MiB heap and lets the VM schedule collections.
Old images awaiting collection can temporarily trigger the automatic low-memory
path. Keep those warnings and report the two configurations separately.

The sensor comparison includes materializing a caller-owned mosaic. The default
Java path uses ImageIO with normal camera and lens processing. LibRaw uses bilinear
RGB16 with camera white balance, sRGB transfer, orientation and no automatic
brightening. Bounds, color and optical corrections can differ. The script checks
full sample fingerprints outside the timed interval across all sensor outputs,
between both Java RGB outputs and separately between npm RGB outputs. The run fails on mismatches. Timing differences
are observations and depend on processor, available cores, VM and file.

### Java streaming and destination reuse

Pass `--streaming` to `compare_imports.py` for full camera RGB16 imports.
Use the control and candidate benchmark classpaths and a compiled LibRaw
client. Each arm gets its own JVM or native process. The default does no
explicit garbage collection. Keep `--isolated` results separate.

```sh
python3 scripts/benchmarks/compare_imports.py "$BASE" "$HEAD" "$NATIVE" \
  --streaming --rounds 3 --warmup 2 --iterations 5 --output target/streaming.jsonl
```

The two revisions run both ImageIO defaults and explicit LOW_MEMORY.
Additional arms consume ordered 128-row strips or lend the reader a
preallocated RGB16 destination in LOW_MEMORY. Reuse includes the live
destination in process peak RSS. The full-frame arms hash after timing.
Strip callbacks hash immediately to avoid retaining an entire frame.
Their wall and CPU totals include hashing. The JSON reports its wall cost
as `consumer_ms`. All Java arms must agree on dimensions, precision and the
full FNV-1a checksum. Native development uses its own crop and colour pipeline.
Require at most 0.80 times native elapsed time and strictly lower process
peak RSS in every paired round for each capture.
