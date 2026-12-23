# Fresh CR3 to sRGB16 imports

[Run 51165233386](https://github.com/carstenartur/Photographer/actions/runs/51165233386)
measured commit [ae282c7](https://github.com/carstenartur/Photographer/commit/ae282c7387bfa6912339980b6b69e78aab9d030c)
on 22 December 2026. The GitHub-hosted Ubuntu 24.04 x86-64 runner used
four workers, Temurin 25, JMH 1.37, Node 24.18.0 and Ubuntu LibRaw 0.21.2.
The log does not identify a CPU model. Download the run's fresh-srgb16
artifact for per-round times, RSS, JVM flags, input hashes and JMH JSON.

Each entry shows the largest ratio to LibRaw across five rounds on each
of sample.cr3, sample-iso-high.cr3 (PowerShot G5 X Mark II) and
eosr-iso-low.cr3 (EOS R). Time and memory maxima may come from different rounds.
A pass requires time ≤ 0.80 and peak process RSS < 1.00 in all 15 comparisons.

| Profile | Full import | Time ratio | RSS ratio | Pass |
|---|---|---:|---:|---|
| Standard | ImageIO | 0.7818 | 2.8685 | No |
| Standard | Node ArrayBuffer | 0.7612 | 1.0285 | No |
| Standard | Java direct | 0.7826 | 2.8672 | No |
| Standard | Node file | 0.7448 | 0.8857 | Yes |
| Compact | ImageIO | 0.7532 | 0.9172 | Yes |
| Compact | Node ArrayBuffer | 0.7686 | 0.9441 | Yes |
| Compact | Java direct | 0.7804 | 0.9158 | Yes |
| Compact | Node file | 0.7465 | 0.8800 | Yes |
| G1 | ImageIO | 0.7594 | 0.8988 | Yes |
| G1 | Node ArrayBuffer | 0.7643 | 0.9386 | Yes |
| G1 | Java direct | 0.7684 | 0.9013 | Yes |
| G1 | Node file | 0.7469 | 0.8817 | Yes |

JMH measured the two Java calls. The Node and native clients timed their own
imports. Each process reopened the file and allocated its own output on
every invocation. Five warmups preceded seven timed imports. We compared
process medians and peak resident memory including warmup. The camera images
agreed across the four Photographer paths. LibRaw quality 0 is an independent
reference with different crop, demosaicing, tone and optical corrections.

The standard 1 GiB run missed the memory target on three paths. The compact
and tuned G1 runs also changed glibc allocation settings for every process.
On a separate shared Linux VM with four pinned CPUs the G1 configuration
passed 60/60 memory comparisons and 36/60 time comparisons. Do not extrapolate
these timings to other machines, CR2, C-RAW, a browser or an interactive Fiji
session. This historical run predates the Fiji benchmark.

[Reproduce the measurements](../cr3-benchmarking.md) · [Runtime settings](../../scripts/benchmarks/README.md#fresh-srgb16-runtime-profiles)

## Headless Fiji comparison

A separate Linux x86-64 VM run on 23 December 2026 measured the plugin
change in [#592](https://github.com/carstenartur/Photographer/pull/592).
JMH 1.37 called `Cr3ColorImporter.open(path)` on sample.cr3 under OpenJDK
21.0.13.1 with ImageJ 1.54j, `-Xms64m -Xmx224m -XX:ActiveProcessorCount=4`
and headless AWT. The baseline uses the importer from da416ef and the same
decoder classes. Each process used five warmups and seven single shots.
The table reports time medians and process high-water marks.

| Order | Importer | ms/import | Peak RSS (KiB) |
|---|---|---:|---:|
| A | Explicit development | 781.4 | 309932 |
| B | Camera default | 580.4 | 300844 |
| B | Camera default | 505.9 | 293956 |
| A | Explicit development | 740.7 | 305796 |

Between the two pairs, extra runs with two, three and one visible processors
gave 1061.9, 685.6 and 2612.4 ms. Fitting the per-count medians with
[BandFit](../../cr3-browser/bench/crx/BandFit.java) and Regelsuche 0.5.5
selected four among the tested counts. This experiment does not set a
global thread limit. The earlier and new renderers differ in color and tone.
The new 5496 × 3668 composite matched the camera path's full RGB16 FNV-1a
fingerprint `7e8fb1e38520d162`. These timings compare two Fiji paths on one
image. They cannot establish a speedup over LibRaw.

## Full import including the Fiji composite

[Run 51360919201](https://github.com/carstenartur/Photographer/actions/runs/51360919201)
on 23 December 2026 tested [#592](https://github.com/carstenartur/Photographer/pull/592)
with the same three files and five rounds per file. Ratios below are the
maximum time and peak RSS relative to LibRaw, computed independently.
The JMH Fiji operation includes the three channel planes and composite
construction, excluding window display. The Node paths use the Node harness.
Each import allocates its output. The [TIFF handoff example](../../examples/cr3-interop/)
runs separately.

| Profile | Full import | Time ratio | RSS ratio | Pass |
|---|---|---:|---:|---|
| Standard | ImageIO | 0.6169 | 2.8638 | No |
| Standard | Node ArrayBuffer | 0.6605 | 1.0274 | No |
| Standard | Java direct | 0.6174 | 2.5046 | No |
| Standard | Node file | 0.6356 | 0.8873 | Yes |
| Standard | Fiji composite | 0.6314 | 2.5375 | No |
| Compact | ImageIO | 0.6161 | 0.9170 | Yes |
| Compact | Node ArrayBuffer | 0.6587 | 0.9416 | Yes |
| Compact | Java direct | 0.6089 | 0.9128 | Yes |
| Compact | Node file | 0.6442 | 0.8793 | Yes |
| Compact | Fiji composite | 0.6185 | 0.9245 | Yes |
| G1 | ImageIO | 0.6042 | 0.9004 | Yes |
| G1 | Node ArrayBuffer | 0.6580 | 0.9457 | Yes |
| G1 | Java direct | 0.6139 | 0.9006 | Yes |
| G1 | Node file | 0.6350 | 0.8780 | Yes |
| G1 | Fiji composite | 0.6212 | 0.9161 | Yes |

All five paths met both thresholds in the Compact and G1 runs. With
standard settings only Node file met both. These runtime profiles are
benchmark configurations. Installing the plugin does not change Fiji's
heap settings. Compare implementations within a run because GitHub may
allocate different hosts between runs.
