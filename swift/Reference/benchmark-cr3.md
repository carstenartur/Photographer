# Native CR3 decoder comparison

Run from the repository root on Linux with JDK 25, Swift 5.9 or newer and
Python 3.10 or newer. The harness compiles only the required Java classes.
It expects `slf4j-api-2.0.17.jar` in the local Maven cache. Set `SLF4J_API`
to a different local SLF4J API jar if needed. No camera, network or GPU is
required.

See the [measured comparison](cr3-results-linux.md) for a run with five
camera files, including both optional adaptive C-RAW originals.

```sh
python3 swift/Reference/benchmark-cr3.py --output /tmp/cr3-results.json
```

By default the harness builds the SwiftPM release target and measures the
G5 X Mark II RAW and C-RAW and EOS R RAW fixtures used by
[the sensor tests](CR3.md). To include the original serial Swift port, point
`--baseline-bin` at a separate release build of that revision, built with the
same Swift compiler. For example, to reuse two existing builds and select
one input, run

```sh
python3 swift/Reference/benchmark-cr3.py \
  --swift-bin .build/release --baseline-bin ../original/.build/release \
  --output /tmp/cr3-versions.json --workers 1 4 -- \
  canon-cr3-imageio/src/test/resources/samples/sample.cr3
```

Passing file paths replaces the default inputs. Adaptive C-RAW files 6587
and 4696 are recognized by SHA-256. The harness checks full native sensor
dimensions and a 64-bit FNV-1a fingerprint of the unsigned sensor codes in
raster order for every trial, including warm-ups. It uses pinned expected
values for the three defaults and two adaptive originals. For other files
it requires agreement with the first Java decode. A mismatch fails the run.

## Equal resource budgets

- One process runs at a time. Both implementations inherit the same mask
  of the first one or four permitted logical CPUs, including runtime threads.
  Each decoder receives that worker limit. The JVM also uses
  `-XX:ActiveProcessorCount`, Serial GC and the JDK 25 incubator Vector API
  so its optional CRX wavelet kernel can run on supported CPUs.
- Each configuration uses two fresh processes per implementation in reversed
  order, by default with two warm-ups and five timed trials in each process.
  Only the serial comparison includes the optional original Swift build.
  No explicit garbage collection is requested between decodes.
- The common default RSS budget is 1024 MiB. A watchdog checks Linux
  `VmHWM` every 10 ms and kills an over-budget process. Each decoder also
  reports its high-water mark after each trial. Exceeding the limit invalidates
  the run. This sampled guard can allow a brief overshoot. Java's `-Xmx`
  is also set to the budget, with JVM overhead counted against the RSS limit.
- Timers start after loading the input into memory and stop after decoding
  the full native raster into a fresh 16-bit array. They include header
  parsing and sensor reconstruction and exclude file I/O, checksums, RGB
  development, display and TIFF export. Wall time is elapsed time. Process
  CPU time sums work across threads, including compilation and GC during
  the measured interval. The JVM CPU clock may have coarser resolution.

## Reading the report

The JSON contains input hashes, toolchain versions, CPU IDs, ordered raw
trials and per-configuration summaries. Use only a report with
`complete` set to `true`. Choose a new output path on each run.

| Field | Meaning |
| --- | --- |
| `median_wall_ms`, `min_wall_ms`, `max_wall_ms` | Elapsed decode time, excluding warm-ups |
| `median_cpu_ms` | Median process CPU time per measured decode |
| `baseline_mib` | Median resident memory after loading the input, before decoding |
| `first_peak_mib` | Largest process high-water mark through the first decode, including startup |
| `peak_mib` | Largest high-water mark across both entire processes for this configuration |

The two peak figures include the runtime, input, output and allocator or
garbage-collector retention. Subtracting the loaded baseline cannot isolate
temporary decoder allocations. CPU affinity does not reserve a physical
core. Repeat on an idle host before drawing small performance distinctions.
These results cover the native decoder only. Apple SIMD, Metal and end-to-end
camera latency require separate measurements on the target hardware.
