# Browser decoder comparison

Use Linux with Node 24, a JDK 21, Maven 3.9, a C compiler and libraw-dev.
Run in cr3-browser. The reference package is version 0.1.0-alpha.2.

```sh
npm run build
mkdir -p ../alpha2
curl -fsSL https://carstenartur.github.io/Photographer/cr3/carstenartur-cr3-decoder-0.1.0-alpha.2.tgz -o target/old.tgz
tar -xzf target/old.tgz --strip-components=1 -C ../alpha2
cc -O3 bench/libraw.c -lraw -o target/libraw
sh bench/compare.sh ../alpha2
```

Each round runs the G5 X Mark II and EOS R fixtures. The JS order reverses in
round two. Every invocation gets a fresh process. For stage rows, the columns
after module and filename give milliseconds for file read through Bayer,
development before optics, optical correction, tone and total, followed by
peak process RSS in MiB and SHA-256 of interleaved little-endian RGB16.
The script stops on a different RGB16 hash. Rows marked raw or rgb show
dimensions, elapsed milliseconds and peak RSS in MiB. Compare medians per
camera and operation. The independent raw runs include metadata, Wasm
initialization and the output copy, so they measure more than the entropy loop.

LibRaw uses one OpenMP thread, bilinear development, camera white balance,
linear 16-bit output and no auto brightening. LibRaw unpack keeps the native
sensor buffer. Its RGB pipeline uses its own crop and omits the browser lens
and picture-style corrections. RSS includes each runtime, and browser-worker
startup, canvas conversion and GPU memory are outside this comparison.

## Alpha 3 results

[Raw measurements](results-alpha3.txt) on Linux with Node 24.24, TeaVM 0.17.1
and LibRaw 0.21.4. Times are medians of three independent processes on a
shared host, with variable scheduling. They are indicative, not a guarantee.

| Stage | G5 X II alpha.2 → alpha.3 | EOS R alpha.2 → alpha.3 |
| --- | ---: | ---: |
| Sensor-only run | 1.388 → 0.814 s | 2.244 → 1.201 s |
| Lens remap | 2.896 → 1.540 s | 3.780 → 1.781 s |
| Full RGB16 with optics and tone | 5.181 → 3.312 s | 7.524 → 4.298 s |
| Peak RSS for full RGB16 | 262.6 → 266.2 MiB | 345.2 → 349.7 MiB |
| LibRaw unpack | 0.380 s / 43.8 MiB | 0.551 s / 63.6 MiB |
| LibRaw RGB16 | 1.560 s / 316.2 MiB | 2.857 s / 468.2 MiB |

The final RGB16 digest was identical across both browser versions for both
files. The remap trades a slightly larger row cache for shared geometry across
quadrants. The sensor result includes setup and the mosaic copy. It does not
isolate the adaptive Rice loop or establish a speedup for every C-RAW file.
