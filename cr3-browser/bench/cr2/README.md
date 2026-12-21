# CR2 decoding on Linux

## Fresh output and streaming development

Measurements on a shared x86-64 Xeon Platinum 8573C with Java 25, Node 24
and native LibRaw 0.21.4. [All trials](stream-results.txt) include file
open and a fresh destination every time. Each process runs one warmup
then three timed reads. Two processes per combination, shuffled with
a fixed seed. The two numbers in each timing cell are medians in ms.
Memory cells show the larger peak RSS in MiB across the two rounds.

| Output | Camera | Java | Node | LibRaw | Peak Java / Node / LibRaw |
|---|---|---:|---:|---:|---:|
| raw | 6D | 554 / 521 | 494 / 362 | 1624 / 779 | 210 / 126 / 43 |
| raw | 5D III | 381 / 407 | 610 / 486 | 1155 / 878 | 227 / 125 / 48 |
| raw | 7D | 515 / 364 | 566 / 392 | 746 / 859 | 197 / 123 / 39 |
| raw | 80D | 971 / 513 | 733 / 1178 | 1104 / 983 | 247 / 135 / 52 |
| rgb | 6D | 1221 / 1050 | 789 / 725 | 1880 / 1589 | 169 / 195 / 312 |
| rgb | 5D III | 1309 / 1655 | 1476 / 1093 | 2330 / 2117 | 181 / 210 / 348 |
| rgb | 7D | 1131 / 941 | 949 / 1082 | 1616 / 1579 | 157 / 177 / 280 |
| rgb | 80D | 1289 / 1431 | 1114 / 1141 | 2155 / 2122 | 195 / 229 / 375 |

Raw means an uncropped 16-bit Bayer buffer. RGB means a complete,
unrotated, active-area, linear, interleaved RGB16 image. LibRaw uses
bilinear interpolation, camera white balance, linear gamma, no auto
brightening and dcraw_make_mem_image for packed RGB. Its processing
pipeline and color transform differ from Photographer's. Only raw sample
hashes are compared across implementations. The RGB timings describe
end-to-end API costs, including LibRaw's packing step. They do not measure
equal visual quality or solely entropy decoding. No Web Worker startup,
network or display time is included.

Both RGB paths won all eight comparisons on time and peak RSS. Median
paired time reductions were 34.5% for Java and 47.3% for Node. Minimum
reductions were 21.8% and 31.5%. Individual timings overlap. Four files
and two rounds on one machine cannot establish a general performance
guarantee. For raw, Java won eight timings and Node seven, but LibRaw
used less memory in every case. Fresh allocation allows the managed
heaps to retain earlier arrays until garbage collection.

The separate delta_MiB column subtracts the process RSS just before
the first read from peak RSS over all four reads. RGB deltas ranged from
109–153 MiB for Java, 140–195 for Node and 278–373 for LibRaw. Raw deltas
were 148–205, 87–101 and 37–50. These figures include runtime growth,
JIT compilation, newly touched pages and garbage collection. They do
not isolate allocations in the decoder. Compare equivalent configurations
when rerunning.

Build the browser package and the ImageIO module first. Place raw.pixls.us
originals 131, 771, 799 and 1294 here as ID.cr2. The following commands
require Linux, Java 25, Node 24, Python 3 and LibRaw development headers.

```sh
export JAVA_TOOL_OPTIONS="-XX:ActiveProcessorCount=2 -XX:+UseSerialGC -XX:-UsePerfData -Xms12m"
export OMP_NUM_THREADS=2
export CLASSES=../../../canon-cr3-imageio/target/classes
javac -cp "$CLASSES" Compare.java Segments.java
g++ -O3 compare.cpp -lraw -o compare
python compare.py
java -Xmx24m -cp ".:$CLASSES" Segments *.cr2
node --max-old-space-size=48 segments.mjs *.cr2
```

The last two probes check gap-free coverage of each row without keeping
the RGB result. Node's old-space limit excludes typed arrays and WebAssembly
memory. The two heap limits cannot be used as process memory figures.

## Output verification

On these four files, full little-endian Bayer SHA-256 values matched
the LibRaw references in both implementations. Java RGB16 CRC32 values
matched the previous Java output. Node RGB16 SHA-256 values matched
full-mosaic development in both the assembled and segment paths.
The segment probes also completed under the limits above. A direct
comparison of the two linear RGB16 streams found one channel on the 7D
and two on the 6D differing by one unit each. The 5D III and 80D agreed
exactly. This is consistent with the different floating-point evaluation
order of the two color transforms.

## WebAssembly table selection

The [four-camera sweep](wasm-prefix-ms.txt) varies the fused lookup
prefix from 10 to 16 bits. Each trial requires WebAssembly and verifies
the full sensor hash across variants. With Regelsuche 0.5.5, fit median
milliseconds against bit count and table size. The balanced design assigns
each camera the same weight. Both the model and the minimum mean time
selected 13 bits (289 ms vs 296 for 12 and 313 for 14). This is an x86-64
tuning set, with no independent ARM measurements. Repeat on each target
architecture with JAR pointing to regelsuche-math-algorithms 0.5.5.

```sh
node tune.mjs > local-ms.txt
javac -cp "$JAR" -d . PrefixFit.java
java -cp ".:$JAR" de.regelsuche.math.algorithms.scientific.PrefixFit local-ms.txt
```

## Historical sensor comparison with reused destinations

The following data predates the streaming RGB and WASM changes. Use revision
29b4331 to reproduce the original JS timings.

Build canon-cr3-imageio and the browser package first. In this directory place
raw.pixls.us originals 131, 771, 799 and 1294 as ID.cr2. Use Java 25, Node 24,
Python 3 and the native LibRaw development package.

```sh
export JAVA_TOOL_OPTIONS="-XX:ActiveProcessorCount=2 -XX:+UseSerialGC -XX:-UsePerfData -Xms12m"
javac -cp ../../../canon-cr3-imageio/target/classes Bench.java
g++ -O3 native.cpp -lraw -o native
python suite.py
```

The [recorded runs](native-results.txt) use LibRaw 0.21.4 directly.
Each trial opens the original and produces an uncropped uint16 Bayer array.
Java and Node reuse the destination after the first frame. Node opens each
file as a Blob. LibRaw constructs a fresh decoder per file. The suite shuffles
the three programs for each image, warms up once, then takes the median of
the next three reads. Two processes per implementation per image. RSS includes
the whole process, warmup, garbage collection and any extra iteration.
Timings on this shared host were variable. No RGB development, browser
worker transfer or display time is included.

| ID | Java ms / ms | Node ms / ms | LibRaw ms / ms | Max RSS MiB Java / Node / LibRaw |
|---|---:|---:|---:|---:|
| 799 | 276 / 411 | 569 / 974 | 1086 / 1006 | 94 / 159 / 43 |
| 771 | 310 / 541 | 1208 / 1169 | 1584 / 2688 | 97 / 164 / 48 |
| 131 | 704 / 642 | 1270 / 848 | 688 / 993 | 89 / 155 / 39 |
| 1294 | 447 / 1087 | 1013 / 1647 | 1567 / 1818 | 103 / 167 / 52 |

Both implementations lost one timing comparison each and consumed more
peak RSS than native LibRaw throughout. Do not interpret these numbers as
a reliable speed or memory lead. Earlier rawpy tests included Python overhead.
Separate SHA-256 checks on all four full little-endian arrays matched the
original rawpy / LibRaw 0.22.2 references after optimization.
