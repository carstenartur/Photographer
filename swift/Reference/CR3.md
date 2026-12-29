# CR3 sensor checks

The Swift reader ports Photographer's Java container, calibration and codec logic.
The entry points are `CR3Decoder.decode(_:)` for the whole Bayer raster and
`CR3Decoder.decodeRows(_:_:)` for ordered sensor rows. Both accept the original
file as `Data`. Passing memory-mapped data avoids a separate full input copy
when the OS can provide a mapping.

## Supported inputs

The initial scope covers unfragmented, single-sample, single-chunk still tracks
with four Bayer planes and 14-bit samples. V1 supports lossless horizontal tiles
and three-level C-RAW with one or two equal tiles. V2 supports the single-tile
adaptive C-RAW profile from `CrxAdaptiveLossyDecoder`. The reader rejects
extended CMP1 headers, ambiguous primary tracks and rasters over 100 million
sites. Burst selection, dual-pixel decoding and CR3 writing are outside this scope.

The decoder exposes IAD1 active bounds, as-shot gains and the integer mean of
the four CTMD black levels where available. Unknown calibration falls back to
the full 14-bit range and nil gains. These tests compare the native sensor
raster before cropping, demosaicing, color conversion and tone mapping.

## Reproduce the regression checks

Run from the root of a full checkout. Debug covers the Java four-site fixture,
truncation, invalid directory fields, entropy bounds, a partial adaptive grid,
real metadata, a wavelet seam and consumer cancellation. Release adds every
sensor site of the 13 repository photographs using a rolling 64-bit FNV-1a
fingerprint over unsigned sample values in raster order.

```sh
swift test --filter CR3Tests
swift test -c release --filter CR3Tests
```

The initial independent checks used Swift 6.0.3 on x86-64 Linux.

| Photographs | Reference and result |
| --- | --- |
| 11 lossless G5 X Mark II and EOS R files | All sensor codes equaled their paired LibRaw TIFFs in [samples](../../canon-cr3-imageio/src/test/resources/samples/reference-manifest.json), including optical-black margins. |
| Two G5 X Mark II C-RAW V1 frames ending in 02 and 03 | Both complete sensor PGMs matched the SHA-256 values in [CrawSensorIT](../../canon-cr3-research/src/test/java/com/photographer/focusstack/cr3/research/CrawSensorIT.java). |
| EOS R8 6587 and cropped EOS R5 4696, C-RAW V2 | Both inputs and both complete sensor PGMs matched the [adaptive registry](../../scripts/research/public-crx/adaptive-craw.tsv). |

For the optional V2 checks, supply local copies of the two CC0 originals from
the registry as `6587.cr3` and `4696.cr3`. Verify their SHA-256 values against
the fourth registry column before testing. No automated test downloads files.

```sh
PHOTOGRAPHER_ADAPTIVE_CR3=/path/to/originals swift test -c release --filter CR3Tests.testFullSensors
```

To compare a fresh complete sensor PGM with a pinned digest, write the ASCII
header `P5 WIDTH HEIGHT 65535\n` with decimal dimensions and a single LF, then
append every unscaled 14-bit code as a big-endian unsigned 16-bit value. Use
`sha256sum` or `shasum -a 256` on the whole file, including the header.
