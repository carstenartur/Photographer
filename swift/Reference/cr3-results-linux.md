# Native CR3 sensor decoding on Linux

This run compared the original decoder with the first optimized Swift revision
`157a0735755a38dde23bc24f30224973717e2036`. It predates the subsequent
packed prefetch buffers and grouped adaptive quantization. Use the
[benchmark protocol](benchmark-cr3.md) to measure another revision.

Measured on 29 December 2026 on an AMD EPYC 9V74 x86-64 host with Swift 6.0.3
in release mode and Temurin 25.0.5.1. Java used the JDK Vector API module
and Serial GC. Swift used SSE2. The original serial Swift build and the Java
code came from `c0178303ed7b038ac5ce17438a7fcb6cfdd2a779`.

Each process had the same 1,024 MiB monitored RSS ceiling and the same CPU
mask as the corresponding process for the other language. Each measurement
covers a resident CR3 through the complete native Bayer raster in a fresh
16-bit array. All 350 decodes, including warm-ups, matched the expected
dimensions and full-raster fingerprints. No file I/O, checksums, RGB
development, focus stacking or TIFF export are timed.

[Raw trials, inputs and toolchains](cr3-results-linux.json) ·
[Protocol and reproduction](benchmark-cr3.md) · [Sensor references](CR3.md)

## Elapsed time

Times in ms are medians of ten measured decodes per configuration. Each of
two fresh processes ran two warm-ups and five timed decodes. Process order
was reversed for the second group. Swift speedup divides the original time
by the new time on one CPU. The old port used a single reader.

| Sensor | Old Swift, 1 CPU | Swift, 1 CPU | Speedup | Java, 1 CPU | Swift, 4 CPUs | Java, 4 CPUs |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| G5 X II RAW | 1022.7 | 282.8 | 3.62× | 341.4 | 154.4 | 139.8 |
| G5 X II C-RAW V1 | 926.6 | 200.8 | 4.61× | 249.3 | 258.8 | 277.6 |
| EOS R RAW | 1546.9 | 383.5 | 4.03× | 1022.7 | 365.2 | 452.0 |
| EOS R8 C-RAW V2 | 1474.7 | 332.5 | 4.44× | 522.9 | 342.4 | 330.3 |
| EOS R5 crop C-RAW V2 | 1495.1 | 271.2 | 5.51× | 320.1 | 342.8 | 175.4 |
| Sum of medians | 6465.9 | 1470.8 | 4.40× | 2456.3 | 1463.5 | 1375.1 |

The sum gives each image one decode and uses unrounded medians. It is a
summary of this particular set, not a timed batch. The CPU mask restricts
the available logical processors, including runtime threads. The shared
host can still vary in speed. The ranges below show how far individual
runs moved. Small differences and the ranking on any one image may change.

## CPU cost and process memory

CPU time is the median across all threads per decode in ms. Elapsed ranges
are the minimum and maximum of the timed trials in ms. Memory figures
are MiB of resident process memory. Loaded is the median before the first
decode. First is the highest peak through the first decode. Series is the
highest peak across both processes including warm-ups.

| Sensor | CPUs | Build | Elapsed range | CPU ms | Loaded | First | Series |
| --- | ---: | --- | ---: | ---: | ---: | ---: | ---: |
| G5 X II RAW | 1 | Original | 797.4–1221.9 | 979.7 | 40.2 | 80.9 | 80.9 |
| G5 X II RAW | 1 | Swift | 257.8–871.4 | 282.8 | 40.3 | 80.9 | 80.9 |
| G5 X II RAW | 1 | Java | 260.8–506.9 | 340.0 | 87.2 | 137.8 | 139.5 |
| G5 X II RAW | 4 | Swift | 114.6–277.8 | 360.5 | 40.2 | 82.0 | 83.4 |
| G5 X II RAW | 4 | Java | 95.1–358.3 | 365.0 | 87.2 | 180.0 | 221.8 |
| G5 X II C-RAW V1 | 1 | Original | 634.2–1913.2 | 926.5 | 28.9 | 70.4 | 70.6 |
| G5 X II C-RAW V1 | 1 | Swift | 174.0–1092.3 | 199.2 | 28.9 | 70.0 | 70.0 |
| G5 X II C-RAW V1 | 1 | Java | 180.8–941.4 | 255.0 | 64.5 | 161.7 | 164.1 |
| G5 X II C-RAW V1 | 4 | Swift | 188.3–631.2 | 427.6 | 28.8 | 71.2 | 72.4 |
| G5 X II C-RAW V1 | 4 | Java | 150.0–583.8 | 470.0 | 64.3 | 165.3 | 406.8 |
| EOS R RAW | 1 | Original | 1080.2–2116.7 | 1453.3 | 56.7 | 117.3 | 117.3 |
| EOS R RAW | 1 | Swift | 336.2–1223.6 | 383.4 | 56.7 | 117.3 | 117.3 |
| EOS R RAW | 1 | Java | 795.5–1424.1 | 1025.0 | 119.0 | 232.1 | 595.9 |
| EOS R RAW | 4 | Swift | 228.9–707.3 | 810.5 | 56.8 | 118.7 | 119.9 |
| EOS R RAW | 4 | Java | 328.3–820.6 | 950.0 | 119.1 | 233.8 | 596.0 |
| EOS R8 C-RAW V2 | 1 | Original | 1107.1–1917.7 | 1448.4 | 32.3 | 83.0 | 83.3 |
| EOS R8 C-RAW V2 | 1 | Swift | 307.0–736.5 | 328.6 | 32.2 | 82.4 | 82.6 |
| EOS R8 C-RAW V2 | 1 | Java | 411.1–761.6 | 520.0 | 71.3 | 178.2 | 475.0 |
| EOS R8 C-RAW V2 | 4 | Swift | 227.6–886.3 | 658.5 | 32.3 | 83.8 | 87.0 |
| EOS R8 C-RAW V2 | 4 | Java | 216.0–542.5 | 660.0 | 71.3 | 183.3 | 477.6 |
| EOS R5 crop C-RAW V2 | 1 | Original | 879.8–2247.7 | 1433.2 | 25.0 | 61.9 | 62.2 |
| EOS R5 crop C-RAW V2 | 1 | Swift | 238.3–874.1 | 271.2 | 25.0 | 61.4 | 61.7 |
| EOS R5 crop C-RAW V2 | 1 | Java | 262.7–1231.1 | 320.0 | 56.6 | 149.6 | 153.3 |
| EOS R5 crop C-RAW V2 | 4 | Swift | 175.7–1006.3 | 711.4 | 25.0 | 62.6 | 64.7 |
| EOS R5 crop C-RAW V2 | 4 | Java | 100.6–408.7 | 520.0 | 56.6 | 155.2 | 156.9 |

A process peak includes its runtime and allocator, compressed input, output
raster and temporary buffers. The JVM can keep memory committed between
trials. In particular, a high series peak cannot establish the memory needed
by one frame. Parallel Swift reads add a bounded prefetch buffer. Narrower
wavelet buffers have a small effect on the total when the input and final
raster dominate.

These measurements do not predict NEON or Metal performance on Apple
hardware. On a device, measure first-use shader compilation separately
from warmed development and compare identical output sizes and profiles.
