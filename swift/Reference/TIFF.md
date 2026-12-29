# CR2 and DNG sensor checks

`CR2Decoder.decode(_:)` reads full-size 14-bit Bayer originals from the four
Canon models in the table. The sensor raster includes masked margins.
`visibleArea` provides the Canon SensorInfo crop. The decoder uses the same
ColorData layouts, gains, pedestal and Bayer phases as
[Cr2Decoder](../../canon-cr3-imageio/src/main/java/com/photographer/focusstack/dng/imageio/Cr2Decoder.java).
It rejects sRAW, mRAW, restart intervals and other camera profiles.

`DNGDecoder.decode(_:)` searches classic TIFF directories and SubIFDs for
a DNG v1 Bayer or three-channel LinearRaw raster. It accepts 10, 12, 14 and
16 bits per component, strips or tiles, uncompressed or lossless JPEG SOF3.
It applies LinearizationTable when present. The Bayer phase is relative to
the stored raster. The display pipeline uses the mean black level rounded
to an integer and the lowest white level across channels. Native samples
are independent of these two approximations. The decoder omits DNG color
profiles, opcodes, orientation, black-level deltas and default crop.

Both readers use the original file buffer and row scratch space to fill one
complete sensor raster. Pass a memory-mapped `Data` when available. Sensor
decoding completes before RGB development begins.

For large lossless JPEG scans the decoder caches short residuals or the
magnitude category in a 13-bit Huffman lookup table. A four-byte refill
falls back to the marker-aware reader whenever a byte is FF. Predictor 1
can reuse identical prefix tables while longer codes still use the correct
component's codebook. CR2 copies each JPEG row fragment directly into the
corresponding Canon slice, including rows crossing a slice boundary.

## Reproduce the comparison

Use a full checkout. The debug tests share the
[synthetic CR2](../../canon-cr3-imageio/src/test/resources/tiny-cr2.hex)
with the Java reader and generate the small DNG inputs locally.

```sh
swift test --filter 'CR2Tests|DNGTests'
PHOTOGRAPHER_TIFF_SAMPLES=/path/to/originals swift test -c release --filter TIFFReferenceTests
```

The second command requires local copies of the five raw.pixls.us originals
with the names below. Tests make no network requests. The Pixel 3a reference
uses the original listed in [SOURCES.txt](../../cr3-browser/photos/SOURCES.txt).
Use the original file hash below to distinguish it from the gallery copy.

| File | Camera | Raster | Original SHA-256 |
| --- | --- | --- | --- |
| [131.cr2](https://raw.pixls.us/getfile.php/131/nice/) | EOS 7D | 5360 × 3516 | `b5e47c5fcf7332ac03e0134926f17a338a42e68c1fd7f83e16f45f4b767544e8` |
| [771.cr2](https://raw.pixls.us/getfile.php/771/nice/) | EOS 5D Mark III | 5920 × 3950 | `ec069b178b9383d80c72f8cdc1b79bd54ca451e7c20793b109d8ad73bef6bdf6` |
| [799.cr2](https://raw.pixls.us/getfile.php/799/nice/) | EOS 6D | 5568 × 3708 | `360842779d08fe4805b4a2fe4979f06fdc6da982c85c3acb181f25bcf4c9f536` |
| [1294.cr2](https://raw.pixls.us/getfile.php/1294/nice/) | EOS 80D | 6288 × 4056 | `8f28465cee09844ffad95dbd3ec91923717a329c5ec4f3f405f5b4fce83aaea3` |
| [3496.dng](https://raw.pixls.us/getfile.php/3496/nice/) | Google Pixel 3a | 4032 × 3024 | `78c7bec867f3f739d43df6f027fad36ead73502d062570ce6ca14f59cdc4a0dd` |

For the initial comparison on x86-64 Linux, Swift 6.0.3 and Java 25 produced
identical SHA-256 values for all five rasters. To recompute the Java reference,
read the full `Cr2Decoder.mosaic()` or `DngLayout.read` output without
subsampling and serialize unsigned samples in row order as two little-endian
bytes each, with no header. The Swift regression test uses a rolling 64-bit
fingerprint of those same sample values. These checks cover native sensor
decoding before any demosaicing, color processing or cropping.

| File | Sensor SHA-256 |
| --- | --- |
| 131.cr2 | `021193290ebe4ce067fdec35a697704c89bca4addd0c414c72398a08c309f75e` |
| 771.cr2 | `d4f894f5e3414125ffa2b8a94637ab44034f9de931a6ca3ef6025c97cbd28a8d` |
| 799.cr2 | `e263df6796a91f1f75479e1bcd6a550bb37a2291a1ce0860636df816e0ea3706` |
| 1294.cr2 | `e134ed67fe75e7976d6236f778d6b28cde3c80de7e9264e1ba684846f99fad27` |
| 3496.dng | `208ca2a92aad33d92bf319a7e200322f154dbbd690a6a9c85f7f0ccf9655563f` |

## DNG export

`DNGEncoder.encode(_:cameraModel:colorMatrix1:)` writes full, unscaled
16-bit Bayer samples to one uncompressed strip with CFA, levels and active
area. Pass the real camera model and a calibrated, row-major 3 × 3 XYZ-to-camera
matrix for D65. The writer emits AsShotNeutral when gains are available.
It does not copy unrelated metadata from the original. The tests round-trip
all four Bayer phases including an offset active area and sample values
above the nominal white level.
A separate Java 25 check reopened the 4 × 2 BGGR export from this example
with `DngLayout.read`. All eight unsigned 16-bit sensor values matched the
input, including 65535.
