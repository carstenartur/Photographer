# Photographer CR3 for the browser

Develop a local Canon RAW file in a module worker. The package includes a
WebAssembly GC build of Photographer's CR3 container, metadata and CRX
decoder. No camera software, server or Java installation is needed at runtime.

Install the alpha with `npm install ./carstenartur-cr3-decoder-0.1.0-alpha.1.tgz`.
For a static site, serve the contents of the installed package together,
preserving the worker and dist paths. Use HTTP or HTTPS and JavaScript MIME
types for the ES modules. A bundler must preserve the worker and Wasm assets.

```js
import { decodeCR3, renderPreview } from '@carstenartur/cr3-decoder';

async function show(file, canvas) {
  const rgb = await decodeCR3(await file.arrayBuffer(), { exposure: 0 });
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
| `decodeCR3(buffer, options?)` | Linear RGB16, interleaved R, G, B, plus original metadata |
| `developRaw(raw, options?)` | Synchronous RGB16 development for repeated adjustments |
| `renderPreview(rgb, maxEdge?)` | Subsampled sRGB ImageData, default longest edge at most 1600 pixels |
| `extractPreview(buffer)` | Embedded JPEG bytes, independent of RAW development |

File operations return promises and preserve the input ArrayBuffer.
A browser module worker is created per call and released on completion.
Node 24 runs decoding on the calling thread. ImageData needs a browser.
Use one file at a time. At 31 MP the RGB array alone takes about 188 MB
and the Bayer array about 63 MB. Input copies, Wasm and the canvas add to
peak memory. The alpha caps input at 128 MiB and sensor output at 55 MP
with at most 16384 pixels per side. These limits do not guarantee that a
particular device has enough memory.

## Development and scope

The browser uses bilinear demosaicing with reflected edges, a single averaged
CTMD black level, as-shot gains and the Photographer camera matrix. Missing
calibration falls back to zero black, sensor maximum, unit gains and the
generic matrix where applicable. Override black, white, gains, matrix and
exposure in stops via the options in index.d.ts. Orientation is reported,
not applied. This version omits active-area cropping, optical corrections,
dual-illuminant interpolation and camera tone curves. Desktop RGB output
can differ. Only the first frame of an unambiguous primary CRX track with
CMP1 is selected. Tested with G5 X Mark II and EOS R fixtures. Safari and
mobile memory limits remain unverified.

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

The project sources are MIT licensed. See NOTICE for the bundled TeaVM runtime.
