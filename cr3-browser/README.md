# Photographer RAW decoder for the browser and Node.js (CR2, CR3 and DNG)

Display Canon CR3, CR2 and DNG files from a URL or develop local RAW files in browser workers. The package includes a
WebAssembly GC build of Photographer's CR3 container, metadata and CRX
decoder. No camera software, server or Java installation is needed at runtime.

[Try the photo gallery](https://carstenartur.github.io/Photographer/cr3/gallery.html) · [Open your own file](https://carstenartur.github.io/Photographer/cr3/) · [npm](https://www.npmjs.com/package/@carstenhammer/cr3-decoder)

```sh
npm install @carstenhammer/cr3-decoder
```

For Fiji and ImageJ, use the separate [RAW Importer (CR2/CR3)](https://imagej.net/plugins/canon-cr3-sensor-importer) plugin. It imports supported Canon CR2 and CR3 files as Bayer mosaics or RGB16 composites. DNG support here applies to the npm package. Existing JavaScript imports use the same `@carstenhammer/cr3-decoder` package name.

Choose Camera Look, Natural or Linear RGB16 for CR3. For DNG try the
[Pixel 3a DNG](https://carstenartur.github.io/Photographer/cr3/gallery.html#3496).
The viewer selects DNG by the URL path extension. Use openDNG for other URLs.

CR2 support starts with 0.1.12. To reproduce the 0.1.13 Node lens optimization,
pin `@carstenhammer/cr3-decoder@0.1.13`. Stable packages use the `latest` tag.
The optional relaxed SIMD kernel accelerates lens sampling for parallel
CR3 imports in Node. Browser deployments still use the portable kernel.
[Full import measurements](https://github.com/carstenartur/Photographer/blob/main/docs/cr3/srgb16-results.md)
cover fresh arrays and local file imports, including peak process memory.
The results depend on runtime settings and hardware.

For a static site, serve the contents of the installed package together,
preserving the worker and dist paths. Use HTTP or HTTPS and JavaScript MIME
types for the ES modules. A bundler must preserve the worker and Wasm assets.

```js
import { decodePreview, renderPreview } from '@carstenhammer/cr3-decoder';

async function show(file, canvas) {
  const rgb = await decodePreview(file, { maxEdge: 1600, exposure: 0 });
  const image = renderPreview(rgb, 1400);
  canvas.width = image.width;
  canvas.height = image.height;
  canvas.getContext('2d').putImageData(image, 0, 0);
  return rgb;
}
```

| Function | Output |
| --- | --- |
| `readMetadata(buffer)` | Camera model, ISO, orientation, dimensions, Bayer phase, sensor depth, frame count and calibration |
| `decodeRaw(buffer, options?)` | First full sensor frame as an unsigned 16-bit array in row order, including masked borders |
| `decodeCR3(file, options?)` | Full active area RGB16, interleaved R, G, B, plus original metadata |
| `decodeCR3Into(file, destination, options?)` | Full RGB16 into a reusable Uint16Array of exactly width × height × 3 elements |
| `decodeCR3Rows(file, onStrip, options?)` | Forward RGB16 strips with optical correction and backpressure |
| `decodePreview(file, options?)` | Reduced RGB16 from one complete Bayer cell per sampling step, longest edge at most maxEdge (default 1600) |
| `developRaw(raw, options?)` | Synchronous RGB16 development for repeated adjustments |
| `renderPreview(rgb, maxEdge?)` | Subsampled sRGB ImageData, default longest edge at most 1600 pixels |
| `extractPreview(buffer)` | Embedded JPEG bytes, independent of RAW development |

File operations accept File, Blob or ArrayBuffer. Prefer a File to read bytes inside the worker. They return promises and preserve the input ArrayBuffer.
By default browser module workers are released on completion. The forward strip path uses a single worker.
Node 24 defaults to the calling thread. ImageData needs a browser.
For full 16-bit sRGB output use `decodeCR3(file, {workers: 4, transfer: 'srgb'})`.
The same option works with `decodeCR3Into` and Node's `decodeCR3File`.
The decoder applies the transfer after the selected look and lens correction.
The returned image carries `transfer: 'srgb'` so `renderPreview` skips a second
conversion. Omitting the option preserves the original linear-light encoding.
Use `look: 'linear'` to disable tone mapping independently of the transfer.

Use one file at a time. At 31 MP the RGB array alone takes about 188 MB
and the Bayer array about 63 MB. Input copies, Wasm and the canvas add to
peak memory. The decoder caps input at 128 MiB and sensor output at 55 MP
with at most 16384 pixels per side. These limits do not guarantee that a
particular device has enough memory.

## Parallel CR3 imports

For a sequence of full-size CR3 imports on a desktop, try
`await decodeCR3(file, {workers: 4})` or `await decodeRaw(file, {workers: 2})`.
The default is 1. Two workers split alternating rows, four split the Bayer
phases of every tile. RGB development uses Wasm SIMD for pixel pairs,
a rolling lens cache per channel and two mirrored strips. With lens correction,
workers own whole rows and share geometry across RGB. Each strip holds up to
48 rows, or 192 without lens correction.
Lens lookahead lives in the channel rings. After entropy decoding, the workers
reuse compressed input space in their private copy for strips and tables. Without lens correction the tone curve runs as each row
finishes. With correction it runs on the remapped strips.
For fresh RGB16 output from native lossless tracks, the workers decode Bayer
rows in chunks into the middle of the newly allocated result. Each plane
resumes with its Rice state and preceding row. The renderer copies the two
source strips and their neighboring rows into shared memory before writing
RGB from the outer edges inward. It keeps a separate mosaic if a crop or
lens mapping could overwrite samples still needed by a later strip.
The result owns a transferable ArrayBuffer. The input stays usable.
For same-size sequences, pass the previous result.data to decodeCR3Into only
after its consumer finishes. The returned data aliases that destination. Keep
it separate from the input. A failed operation may have written some rows.

Browsers need cross-origin isolation for shared memory, for example
`Cross-Origin-Opener-Policy: same-origin` and
`Cross-Origin-Embedder-Policy: require-corp` with same-origin assets.
Without shared memory, or without SIMD for RGB, the normal path runs.
Parallel File and Blob imports copy up to 4 MiB at a time into the shared
workspace. Node 24 runs one lossless partition on the calling thread, which
can block the event loop during each compute phase. Use a dedicated worker
for latency-sensitive Node servers. Browser UI threads only coordinate.
Keep parallel.js, partition.js and dist/render.wasm
alongside the other package assets. Node also loads dist/render-relaxed.wasm
when available and supported. It uses relaxed SIMD only for bounded lens
coordinates. RGB16 quantization retains saturating conversion. Parallel calls share a queue, workers and
scratch memory until five seconds of inactivity. For native lossless CRX V1, one TeaVM instance validates the directory.
Workers read the checked plane extents directly from shared memory, decode
adaptive Rice symbols and runs, and write to disjoint Bayer sites.
C-RAW keeps one TeaVM decoder per worker. Startup and peak memory can outweigh throughput gains.
Use strips for memory-constrained devices. Previews, strips and DNG keep
their existing execution paths.

For a burst, overlap decoding the next CR3 file with developing the current
one. The sequence accepts a synchronous iterable of Blobs or ArrayBuffers.
Frame indices start at zero and callbacks run in order, one at a time.

```js
import {decodeSequence} from '@carstenhammer/cr3-decoder';

await decodeSequence(files, async (frame, strip) => {
  await writeRows(frame, strip.y, strip.width, strip.data);
}, {look: 'natural', streaming: true, rows: 64});
```

With `streaming: true`, the current frame and one subsequent frame use
independent CRX cursors. The second pauses at its first band until the
current frame completes. Rows arrive in ascending order and callbacks
never overlap. Each frame retains its own compressed input. For the lowest
peak memory, await `decodeCR3Rows` for one file at a time instead.

The callback borrows the RGB16 data until it settles. A rejected callback
or an AbortSignal stops delivery. The default sequence mode retains up to
two Bayer mosaics and worker scratch. In this mode browsers run the
two stages in separate workers. Node uses two decode workers when shared
memory and SIMD are available and develops strips on the calling thread.

Maven installs the locked AssemblyScript compiler under kernel/ at build
time and compiles kernel/render.ts, kernel/plane.ts and kernel/canon.ts alongside the TeaVM decoder. No compiler
is shipped. Run `python3 test/parallel.py` after packaging with Playwright
and Chromium available to compare full RGB16 in an isolated browser.
The CR3 full import comparison workflow calls compare_imports.py with
`--npm` to time fresh reads from the staged package, Java and LibRaw.
It checks all sensor hashes and compares npm RGB16 across worker counts.
Different RGB processing and crop choices limit cross-library comparisons.
Peak RSS is the high-water mark of the process including warmup.

## Full resolution with bounded RGB storage

The CR3 viewer uses `decodeCR3Rows` for full resolution. This path consumes
interleaved rows from lossless or C-RAW tile planes through TeaVM. It holds
a sensor band, three interpolation rows and a lens-dependent RGB window.

For a complete RGB16 image, `decodeCR3` uses the same forward decoder with
a Blob or File in a single browser worker that supports `FileReaderSync`.
For in-memory ArrayBuffers and Node it uses bulk transfers to avoid repeated
Wasm calls. That path retains the Bayer mosaic during development. The
multi-worker path keeps its parallel partitioning. Use `decodeCR3Rows` to
avoid allocating a complete mosaic on all platforms.

When a browser worker supports `FileReaderSync`, these two paths read
a Blob or File on demand. A per-file cache holds up to 32 pages of 128 KiB.
Large reads can bypass the cache. The browser may also retain the backing
Blob. The HTTP viewer still downloads the remainder of the original on RAW
development. This change saves a contiguous input copy in the worker.
Node, ArrayBuffer inputs and browsers without synchronous worker reads use
the in-memory byte path.

For a custom canvas use the forward path directly.

```js
import { decodeCR3Rows, canvasWriter } from '@carstenhammer/cr3-decoder';

const controller = new AbortController();
const info = await decodeCR3Rows(file, canvasWriter(canvas), {
  rows: 32,
  signal: controller.signal
});
console.log(info.width, info.height, info.corrected);
```

For RGB16 processing supply your own callback instead of canvasWriter. It receives
`{ data, width, height, imageHeight, y }` with interleaved unsigned RGB16.
Set `rows` to an integer from 1 to 256 (default 64). Strips start at row `y` and arrive
in ascending order. The last strip may be shorter. The decoder
awaits each callback before reusing its buffer. Do not detach it. Use
`data.slice()` if you must retain a strip after the callback completes.
The returned promise resolves to the same metadata and development flags as
decodeCR3, without a data array. Callback failures and cancellation reject it.

Discard partial results on failure. The original `decodeStrips` API retains
its alternating top and bottom order and its limit of 64 rows. For that API
the browser transfers the Bayer mosaic to a second development worker. Demosaicing and optical correction retain the source rows
needed for lens displacement and interpolation. The canvas writer reuses one
RGBA strip. The compressed input, full Bayer mosaic and final canvas still
require memory. Full-size canvas limits vary across browsers. Use decodePreview
for constrained devices. The strip API reads the entire file.

## Display CR3 and DNG files from a web server

[Open the live gallery](https://carstenartur.github.io/Photographer/cr3/gallery.html).
DNG support starts with 0.1.0-alpha.7. Copy the complete
package to your static server under /cr3/ or import
`@carstenhammer/cr3-decoder/viewer` in a browser bundle.

```html
<script type="module" src="/cr3/viewer.js"></script>
<cr3-image src="/photos/IMG_1234.CR3" width="800" loading="lazy"
           alt="A heron at the river" controls></cr3-image>
```

For DNG, use a .dng URL and a range-enabled server. The component shows the largest supported embedded JPEG if present. For CR3 the component displays the embedded thumbnail followed by the
larger camera JPEG. It defers Wasm, the sensor data and RAW development until
requested. The controls switch between the camera JPEG and the corrected RAW
preview and provide fullscreen and original file access. When ready, call
`await element.develop(true)` to render a full-size canvas. This has a high
memory cost. Use the decoder directly to retain all 16 bits per channel.

```js
import { openCR3 } from '@carstenhammer/cr3-decoder/http';
import { decodeCR3 } from '@carstenhammer/cr3-decoder';

const request = new AbortController();
const photo = openCR3('/photos/IMG_1234.CR3', { signal: request.signal });
const jpeg = await photo.preview(); // Blob or null
console.log(photo.bytes, photo.size);
const rgb = await decodeCR3(await photo.file());
```

- Serve immutable RAW files without HTTP content encoding with byte ranges (206 and Content-Range).
  Across origins allow CORS and expose Content-Range and ETag. The reader
  compares visible validators and size between responses. Prefer versioned URLs.
  Anyone with access to the URL can obtain the original including private metadata.
- Each reader serializes requests and retains one contiguous prefix in memory.
  A successful range sequence fetches every byte at most once. Drop the reader
  after use. Removing the element aborts outstanding downloads.
- A server ignoring Range stops automatic loading by default. Opt into the
  full download with `allow-full` or `{allowFull:true}`. An explicit `file()`
  accepts a full response. The reader bounds the box search to 512 KiB, JPEGs
  to 8 MiB each and input to 128 MiB. It recognizes Canon THMB and PRVW
  in standard 32-bit boxes before mdat. Unrecognized layouts can still use RAW.
- Listen on the element for `cr3error` and `cr3stage`. Stage detail includes
  `stage`, elapsed `ms`, cumulative RAW payload `bytes` and total file `size`.
  JPEG timings start at load, RAW timings at activation. Measurements use
  two animation frames after drawing as a paint approximation. They exclude
  initial page setup. Bytes exclude headers, scripts and Wasm and can include
  cached responses. Use the browser network panel for wire traffic.
- Run `python3 bench/mobile.py` from cr3-browser with Playwright, Chromium
  and WebKit installed. Each preset and file gets three fresh processes.
  Host renderer RSS includes browser overhead and excludes other processes.
  See [measurements](https://github.com/carstenartur/Photographer/pull/545).

## Example photographs

The [gallery](https://carstenartur.github.io/Photographer/cr3/gallery.html) opens in English or German.
Select a photograph, develop the RAW preview, then switch back to the camera JPEG.
Expand **Full resolution** to run the strip decoder. The table shows RAW payload
for the selected image, excluding the small separate navigation thumbnails.

| Photograph | Camera | Bytes through JPEG | Original bytes |
|---|---|---:|---:|
| [Wild mallow](https://carstenartur.github.io/Photographer/cr3/gallery.html#5634) | EOS R7 | 373,772 | 13,509,466 |
| [Across the lake](https://carstenartur.github.io/Photographer/cr3/gallery.html#3506) | PowerShot G5 X Mark II | 658,962 | 16,665,658 |
| [Quiet morning](https://carstenartur.github.io/Photographer/cr3/gallery.html#4654) | EOS-1D X Mark III | 562,909 | 10,173,528 |
| [Kitchen colours](https://carstenartur.github.io/Photographer/cr3/gallery.html#4696) | EOS R5 | 355,810 | 6,975,574 |
| [On the path](https://carstenartur.github.io/Photographer/cr3/gallery.html#3496) | Google Pixel 3a (DNG) | 134,379 | 12,413,696 |

The DNG copy omits the GPS directory. Its decoded sensor samples are unchanged.
The RAW files and extracted thumbnails are hosted on GitHub Pages separately
from npm. See [CC0 source URLs and SHA-256 checksums](https://carstenartur.github.io/Photographer/cr3/photos/SOURCES.txt).
For the current repository gallery, serve the files under `photos/<id>.cr3` or `photos/<id>.dng` and
`photos/<id>.jpg` beside gallery.html. The [benchmark page](https://carstenartur.github.io/Photographer/cr3/benchmark.html)
keeps the original two indoor scenes for comparisons.

To reproduce the hosted gallery from a built checkout on Linux, run the following
in `cr3-browser`. This downloads about 60 MB to the ignored photo directory.
Serve the directory with byte ranges enabled.

```sh
set -e
base=https://carstenartur.github.io/Photographer/cr3/photos
for id in 5634 3506 4654 4696 3496; do
  raw=cr3
  if [ "$id" = 3496 ]; then raw=dng; fi
  for ext in "$raw" jpg; do
    curl -fsSL "$base/$id.$ext" -o "photos/$id.$ext"
  done
done
awk 'NF == 3 && $1 ~ /^[0-9]+$/ {print $2 "  photos/" $1 ($1 == 3496 ? ".dng" : ".cr3")}' photos/SOURCES.txt | sha256sum --check
```

## RAW rendering

Choose `look: 'camera'` (default), `'natural'` or `'linear'` with decodePreview,
decodeCR3, decodeStrips or developRaw. The gallery applies the selection to
both preview and full resolution. The canvas displays sRGB.
Use the RGB16 arrays for linear work. Setting cameraTone to false also bypasses
display transforms. Natural uses a mild shoulder without a camera style.

Camera Look approximates the embedded JPEG. For the three supported EOS gallery
styles the display matrix and curve were fitted together on samples 4696,
5634 and 4654 using downsampled RGB pairs, a robust loss and neutral row sums.
On ten other files from the same three scenes (4655, 4692–4695, 4697–4698,
5633, 5635 and 5636), mean absolute RGB error against the embedded JPEG
fell from 20.99 in alpha.6 to 17.44 in alpha.7. Previews used maxEdge 720
and both images were resized to 240 × 160 before averaging 8-bit channel errors.
Refitting on two scenes at a time lowered error on each excluded scene
(R5 22.76 to 18.93, R7 24.22 to 23.62, 1D X III 17.45 to 14.94).
The three scenes are too few to establish general accuracy. Other supported
styles retain the peak curve. Unsupported styles retain linear RGB.

## Development and scope

Alpha 6 reads as-shot white balance and sensor levels from Canon ColorData
versions 16–19, 32, 33, 48 and 65. The gallery uses a display curve for the
EOS R5 and EOS-1D X Mark III (style 0x81) and EOS R7 (0x87). Use
`cameraTone: false` for linear output. Camera JPEG colours remain a reference.

Full development uses bilinear demosaicing with reflected edges, a single
averaged CTMD black level, as-shot gains and the Photographer camera matrix.
The preview decodes the same CRX stream but keeps selected 2×2 cells only.
It can alias fine detail. Use decodeCR3 for exports. The JPEG preview is
a separate operation. Use decodeRaw when sensor borders must be preserved.

By default, the developer crops to the active sensor area and uses the Java
LensProfiles calibration and crop solver for the G5 X Mark II and the EOS R
with RF 24–105 mm F4 L or RF 85 mm F2 Macro. The renderer corrects radial
distortion, lateral chromatic aberration and vignetting with a bounded row
cache. The fallback CameraToneCurve peak mapping runs in linear light for supported
camera and Picture Style combinations. renderPreview applies the sRGB transfer to linear input.
The corrected and toned flags report which steps ran. The source orientation
is reported but not applied. Desktop output can differ due to black level,
sampling and quantization. No bit-exact RGB match is claimed.

Use {optics:false, cameraTone:false, crop:false} with decodeCR3 for a full
sensor development without those adjustments. Disabling crop also disables
calibrated optics. Set shading between 0 and 1 to control vignetting separately.
Only the first sample of an unambiguous primary CRX track is developed.
The repository includes reproducible measurements in cr3-browser/bench.

## Build and verification in the Photographer checkout

From the repository root with JDK 25 and Maven 3.9, run

```sh
mvn -Pbrowser -pl cr3-browser -am clean verify
```

Omit `-pl cr3-browser -am` to verify the whole application with the browser module.
The Java libraries still target Java 21. Maven provisions Node 24, compiles TeaVM,
runs the Node tests and builds a tarball under `cr3-browser/target`. The workspace
manifest stays private and unversioned. Maven supplies the exact reactor version to
`target/npm/package.json` and verifies it against the parent. Snapshots stay private.
Use `mvn clean verify` in this directory for a browser-only build. To open
[the demo](http://127.0.0.1:8080/demo.html), run
`python3 -m http.server 8080 --bind 127.0.0.1` here after compilation.

The browser profile compares the staged package against the current Java JARs.
For 13 CR3 files it checks both single and parallel Bayer SHA-256 hashes and the
embedded JPEG, plus dimensions, ISO, orientation and camera model. The checked-in
hashes also catch regressions shared by both implementations. Generated DNGs cover
packed samples, both byte orders, SubIFDs, tiles, LinearRaw and seven SOF3 predictors.
The tests compare sensor codes. Developed RGB can differ with black-level estimation,
demosaicing and display rendering. The source generator copies shared Java classes
and adapts imports. Platform classes isolate JVM word loads, vector dispatch and
resource loading from browser implementations.

On Linux with Node 24, a C compiler, pkg-config and libraw-dev, run
`sh bench/reactor.sh` here after the joint build. Pass CR3 paths to select other
inputs. Each row reports elapsed milliseconds inside a fresh process and peak
resident MiB including the runtime. Compare raw rows for similar work. RGB settings
and preview sizes vary by implementation. Use repeated runs on an idle host.

The Maven Release Plugin updates the parent and browser module together. The
release workflow verifies the stable checkout, checks the packed name, version and
integrity, then passes the same tarball to the npm job. Before the first publication,
configure the npm trusted publisher for `carstenartur/Photographer`,
`deploy-release.yml`, environment `release`. Use `npm_only` on main or the
`release: npm` label on a merged same-repository PR for an npm-only release.
The Maven Release Plugin runs locally on the runner. Only the npm tarball is published.
Choose a new version for subsequent releases if the package changes.
Dry runs skip publication. A retry accepts only identical bytes for an existing version.

Run `python3 test/browser.py` with Playwright, Chromium and WebKit installed.
The mobile device presets exercise layout and touch settings on the host engine.
On macOS with Xcode and available iOS runtimes, `python3 test/safari.py` opens
Safari and boots one idle iPhone and one idle iPad simulator in sequence.
Simulator results do not establish device memory limits.

The project sources are MIT licensed. See NOTICE for TeaVM and the Lensfun
calibration data under CC BY-SA 3.0. Preserve dist/lensfun when redistributing.

## DNG

Use `readDNGMetadata(file)`, `extractDNGPreview(file)` (JPEG Blob or null),
`decodeDNGRaw(file)` (sensor), `decodeDNGPreview(file)`, `decodeDNG(file)`
or `decodeDNGStrips(file, onStrip)` with a Blob or ArrayBuffer. Development
defaults to Natural. Select `look: 'linear'` for untone-mapped RGB16.

```js
import {openDNG, decodeDNGPreview, renderPreview} from '@carstenhammer/cr3-decoder';
const remote = openDNG('/photos/example.dng');
const metadata = await remote.metadata();
const jpeg = await remote.preview(); // null if no directly usable JPEG
// On demand, fetch the remaining ranges and render from sensor samples.
const pixels = renderPreview(await decodeDNGPreview(await remote.file()));
```

The HTTP reader requires byte ranges and exposed Content-Range across origins.
It limits metadata and preview requests to 16 MiB in total. Decoding requires
the entire file (128 MiB maximum) and a sensor buffer (up to 64 MP).
Classic TIFF directories and SubIFDs, strips and tiles, little and big endian,
and uncompressed 10/12/14/16-bit Bayer are supported. Colour is approximate.
The developer uses AsShotNeutral and a single inverted ColorMatrix (preferring
Matrix2), mean black, WhiteLevel and default crop. No dual-illuminant blending,
opcode processing, lens shading maps, automatic orientation or DCP look tables.

Lossless JPEG (compression 7, SOF3) supports predictors 1–7, one interleaved
scan, equal sampling and self-contained Huffman tables. Restart markers,
lossy JPEG and JPEG XL are unsupported. The decoder rejects unknown encodings.
The complete mosaics matched independent LibRaw output on raw.pixls.us
samples 752, 827, 873, 882, 915, 1052, 2206 and 3496. This compares sensor
values before colour processing.

Three-channel chunky LinearRaw DNG is also accepted, including the SOF3 and
LinearizationTable layout in iPhone 12 Pro sample 4264. Its three linearized
channels matched LibRaw. This is basic ProRAW import, without Apple's gain
maps, semantic masks or proprietary rendering. `decodeDNGRaw` returns interleaved
camera RGB with pattern `RGB` for this layout. A LinearRaw input is limited
to 32 MP. Full development may consume several hundred MiB on mobile devices.

## Canon CR2

Full-size 14-bit Bayer files tested on EOS 7D, 5D Mark III, 6D and 80D.
Other models, sRAW and mRAW are outside the supported subset. The CR2
reader returns sensor coordinates and reports orientation without rotating.

```js
import {openCR2, decodeCR2Preview, decodeCR2} from '@carstenhammer/cr3-decoder';
const remote = openCR2('https://example.org/photo.cr2');
const jpeg = await remote.preview(); // embedded JPEG Blob via HTTP ranges
const file = await remote.file();
const preview = await decodeCR2Preview(file, {maxEdge: 1200});
const rgb = await decodeCR2(file, {look: 'linear'});
```

Local File and ArrayBuffer inputs also work with readCR2Metadata,
extractCR2Preview, decodeCR2Raw and decodeCR2Strips. Natural applies
+0.45 EV by default and a display curve. Choose linear for scientific use
or decodeCR2Raw for untouched samples. Color and clipping are approximate.

To stage the extra CC0 gallery images, run `node photos/prepare-cr2.mjs`
from cr3-browser with curl and ImageMagick installed. Serve the resulting
photos directory with HTTP range support alongside the original CR3/DNG
assets. The npm tarball contains no camera originals.

For a series with matching sensor dimensions, use
`await decodeCR2RawInto(file, previous.data)` after consuming the previous
frame. This overwrites the unsigned 16-bit array and runs on the calling
thread. In browsers, call it in your own worker. For single frames use
`decodeCR2Raw(file)` with a Blob or File. Predictor 1 uses bounded input
windows and the quick preview keeps only sampled cells and one sensor row.

The gallery serves each CR2 in six static parts prepared by the staging
script. The first contains the embedded JPEG. Subsequent requests complete
the original for local RAW decoding. The download link points to raw.pixls.us.

### Stream CR2 RGB16 segments

For predictor 1, `decodeCR2` develops directly into its RGB16 result.
A private WebAssembly instance unpacks the lossless scan using
`dist/canon.wasm`. Serve that file alongside the existing kernels.
JavaScript handles missing WebAssembly support and small inputs.
Other predictors retain the general SOF3 decoder.

Use `decodeCR2Segments` inside your own worker to skip both the full Bayer
and the full RGB allocation. Pass a File or Blob for bounded input reads.

```js
import {decodeCR2Segments} from '@carstenhammer/cr3-decoder';
let clipped = 0;
const info = await decodeCR2Segments(file, ({x, y, width, data}) => {
  for (let i = 0; i < 3 * width; i += 3) {
    if (data[i] === 65535) clipped++;
  }
}, {look: 'linear'});
console.log(info.width, info.height, clipped);
```

Each callback receives a borrowed interleaved Uint16Array at (x, y) in
the output image. Copy with `data.slice()` if retaining the segment.
Callbacks run synchronously in vertical slice order. Several segments
can share a y coordinate. Discard partial output if decoding rejects.
The existing async `decodeCR2Strips` interface still produces complete
horizontal strips and retains the mosaic.

### Local files in Node.js

For repeated full RGB16 imports with shared Wasm memory and SIMD, the
Node entry point opens each file inside the worker queue and reads it
directly into shared scratch. Use two or four workers (default four).
The regular file must be at most 128 MiB. For lossless files the caller
runs one partition and the remaining partitions run in worker threads.
Use a dedicated calling thread if event-loop latency is important.

```js
import {decodeCR3File} from '@carstenhammer/cr3-decoder/node';

const first = await decodeCR3File('frame-1.cr3');
// Finish consuming first.data before overwriting it with a same-size frame.
const next = await decodeCR3File('frame-2.cr3', {destination: first.data});
```

The optional destination must have exactly three Uint16 samples per
developed pixel. A failed import can leave it partially written.
