# Photographer CR3 and DNG for the browser

Display Canon CR3 and DNG files from a URL or develop local RAW files in browser workers. The package includes a
WebAssembly GC build of Photographer's CR3 container, metadata and CRX
decoder. No camera software, server or Java installation is needed at runtime.

[Try the photo gallery](https://carstenartur.github.io/Photographer/cr3/gallery.html) · [Open your own file](https://carstenartur.github.io/Photographer/cr3/) · [npm](https://www.npmjs.com/package/@carstenhammer/cr3-decoder)

```sh
npm install @carstenhammer/cr3-decoder@alpha
```

Alpha 7 adds Camera Look, Natural and Linear RGB16, and DNG support. Try the
[Pixel 3a DNG](https://carstenartur.github.io/Photographer/cr3/gallery.html#3496).
The viewer selects DNG by the URL path extension. Use openDNG for other URLs.

For reproducible builds, pin `@carstenhammer/cr3-decoder@0.1.0-alpha.7`.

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
| `decodeRaw(buffer)` | First full sensor frame as an unsigned 16-bit array in row order, including masked borders |
| `decodeCR3(file, options?)` | Full active area RGB16, interleaved R, G, B, plus original metadata |
| `decodePreview(file, options?)` | Reduced RGB16 from one complete Bayer cell per sampling step, longest edge at most maxEdge (default 1600) |
| `developRaw(raw, options?)` | Synchronous RGB16 development for repeated adjustments |
| `renderPreview(rgb, maxEdge?)` | Subsampled sRGB ImageData, default longest edge at most 1600 pixels |
| `extractPreview(buffer)` | Embedded JPEG bytes, independent of RAW development |

File operations accept File, Blob or ArrayBuffer. Prefer a File to read bytes inside the worker. They return promises and preserve the input ArrayBuffer.
Browser module workers are released on completion. Strip decoding uses two sequential workers.
Node 24 runs decoding on the calling thread. ImageData needs a browser.
Use one file at a time. At 31 MP the RGB array alone takes about 188 MB
and the Bayer array about 63 MB. Input copies, Wasm and the canvas add to
peak memory. The alpha caps input at 128 MiB and sensor output at 55 MP
with at most 16384 pixels per side. These limits do not guarantee that a
particular device has enough memory.

## Full resolution with bounded RGB storage

Starting with alpha.5 the viewer renders full-resolution images in strips.
For a custom canvas use the same path directly.

```js
import { decodeStrips, canvasWriter } from '@carstenhammer/cr3-decoder';

const controller = new AbortController();
const info = await decodeStrips(file, canvasWriter(canvas), {
  signal: controller.signal
});
console.log(info.width, info.height, info.corrected);
```

For RGB16 processing supply your own callback instead of canvasWriter. It receives
`{ data, width, height, imageHeight, y }` with up to 64 rows of interleaved
unsigned RGB16. Place each strip at row `y`. Strips alternate between the top
and bottom of the image. Within each strip rows run downwards. The decoder
awaits each callback before reusing its buffer. Do not detach it. Use
`data.slice()` if you must retain a strip after the callback completes.
The returned promise resolves to the same metadata and development flags as
decodeCR3, without a data array. Callback failures and cancellation reject it.

The browser transfers the Bayer mosaic from the Wasm worker to a fresh
development worker. Demosaicing and optical correction retain the source rows
needed for lens displacement and interpolation. The canvas writer reuses one
RGBA strip. The compressed input, full Bayer mosaic and final canvas still
require memory. Full-size canvas limits vary across browsers. Use decodePreview
for constrained devices. The strip API reads the entire file.

## Display CR3 and DNG files from a web server

[Open the live gallery](https://carstenartur.github.io/Photographer/cr3/gallery.html).
Use alpha.7 or newer for DNG. Copy the complete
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
both preview and full resolution. The canvas always applies sRGB encoding.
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
camera and Picture Style combinations. renderPreview applies the sRGB transfer.
The corrected and toned flags report which steps ran. The source orientation
is reported but not applied. Desktop output can differ due to black level,
sampling and quantization. No bit-exact RGB match is claimed.

Use {optics:false, cameraTone:false, crop:false} with decodeCR3 for a full
sensor development without those adjustments. Disabling crop also disables
calibrated optics. Set shading between 0 and 1 to control vignetting separately.
Only the first sample of an unambiguous primary CRX track is developed.
The repository includes reproducible measurements in cr3-browser/bench.

## Build and verification in the Photographer checkout

Use a JDK 21, Maven 3.9 and Node 24. From cr3-browser run

```sh
npm run build
npm test
npm pack
python3 -m http.server 8080 --bind 127.0.0.1
```

Open [the demo](http://127.0.0.1:8080/demo.html). No npm dependencies are
required. This optional module is separate from the desktop Maven reactor.
The build stages Java sources under target, substitutes a seekable byte
buffer and serial scheduling, selects the scalar wavelet path and adapts
big-endian loads. Recheck prepare.mjs when those JVM implementation details
change. The Java sources in the other modules remain unchanged.

The 13 SHA-256 values in test/hashes.txt cover every little-endian Bayer
sample. To verify the reference independently with the original Java sources,
set SLF4J_API to the absolute path of a local slf4j-api 2.x jar and run

```sh
mkdir -p target/reference
javac -cp "$SLF4J_API" -d target/reference \
  $(find ../canon-cr3-codec/src/main ../canon-cr3-container/src/main -name '*.java' ! -name CrxWaveletVectors.java) \
  test/Reference.java
s=../canon-cr3-imageio/src/test/resources/samples
LC_ALL=C; export LC_ALL
java -cp "target/reference:$SLF4J_API" Reference "$s"/*.cr3 "$s"/research/*.cr3 | diff -u test/hashes.txt -
```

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
