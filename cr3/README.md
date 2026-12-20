# Photographer CR3 for the browser

Develop a local Canon RAW file in a module worker. The package includes a
WebAssembly GC build of Photographer's CR3 container, metadata and CRX
decoder. No camera software, server or Java installation is needed at runtime.

Download the [alpha tarball](https://carstenartur.github.io/Photographer/cr3/carstenhammer-cr3-decoder-0.1.0-alpha.3.tgz) and install it with `npm install ./carstenhammer-cr3-decoder-0.1.0-alpha.3.tgz`.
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
A browser module worker is created per call and released on completion.
Node 24 runs decoding on the calling thread. ImageData needs a browser.
Use one file at a time. At 31 MP the RGB array alone takes about 188 MB
and the Bayer array about 63 MB. Input copies, Wasm and the canvas add to
peak memory. The alpha caps input at 128 MiB and sensor output at 55 MP
with at most 16384 pixels per side. These limits do not guarantee that a
particular device has enough memory.

## Development and scope

Full development uses bilinear demosaicing with reflected edges, a single
averaged CTMD black level, as-shot gains and the Photographer camera matrix.
The preview decodes the same CRX stream but keeps selected 2×2 cells only.
It can alias fine detail. Use decodeCR3 for exports. The JPEG preview is
a separate operation. Use decodeRaw when sensor borders must be preserved.

By default, the developer crops to the active sensor area and uses the Java
LensProfiles calibration and crop solver for the G5 X Mark II and the EOS R
with RF 24–105 mm F4 L or RF 85 mm F2 Macro. The renderer corrects radial
distortion, lateral chromatic aberration and vignetting with a bounded row
cache. The CameraToneCurve peak mapping runs in linear light for supported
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
