# CR2 unpacking on Linux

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

## Prefix selection

The initial scan of the 6D fixture varied the fused Huffman lookup from
10 to 16 bits. Regelsuche 0.5.5 fitted median time against bit count and
table size. The predicted minimum was 13 bits, shared by both readers.
11 bits had the lowest individual observation. This is a tuning heuristic
on one file, not a held-out result. To repeat with the current decoder
and a local regelsuche-math-algorithms 0.5.5 JAR:

```sh
node tune.mjs > local-ms.txt
javac -cp "$JAR" -d . PrefixFit.java
java -cp ".:$JAR" de.regelsuche.math.algorithms.scientific.PrefixFit local-ms.txt
```
