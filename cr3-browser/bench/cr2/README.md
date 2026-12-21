# CR2 unpacking on Linux

Build canon-cr3-imageio and the browser package first. In this directory place
raw.pixls.us originals 131, 771, 799 and 1294 as ID.cr2. With Java 25, Node 24
and rawpy 0.28.0 installed, run:

```sh
javac -cp ../../../canon-cr3-imageio/target/classes Bench.java
python suite.py
```

Each cell gives median elapsed milliseconds / peak process RSS in MiB.
One warmup and three measured reads per process, file open to unpacked Bayer
array, including file input, excluding demosaicing and display. RSS includes
the runtime, warmup and garbage collection. LibRaw 0.22.2 via rawpy. Node
uses the package directly without Web Workers. These short runs on a shared
host had variable load, including the npm suite during the first case.
They do not establish a general speed ranking or browser memory usage.

| Camera / ID | Java | Node | LibRaw |
|---|---:|---:|---:|
| 6D / 799 | 1067 / 166 | 1671 / 233 | 1283 / 64 |
| 5D Mark III / 771 | 1054 / 179 | 1905 / 231 | 811 / 69 |
| 7D / 131 | 820 / 164 | 1733 / 228 | 644 / 61 |
| 80D / 1294 | 1746 / 396 | 2716 / 261 | 1058 / 73 |

Separate validation compared SHA-256 of every uncropped little-endian uint16
sample against rawpy raw_image. Both decoders matched all four files.
