# Canon CR2 support

The ImageIO service in cr3-imageio selects the CR2 reader before generic
TIFF providers. The browser package exposes [CR2 functions](../../cr3-browser/README.md#canon-cr2).
Both readers support the tested little-endian full-size 14-bit Bayer
layouts from EOS 7D, 5D Mark III, 6D and 80D. Other models, alternate
ColorData layouts, reduced sRAW/mRAW and restart intervals are unsupported.

```java
BufferedImage rgb = ImageIO.read(file);
try (var input = ImageIO.createImageInputStream(file)) {
    var decoder = new com.photographer.focusstack.dng.imageio.Cr2Decoder(input);
    short[] sensor = decoder.mosaic();
    int width = decoder.sensorWidth();
}
```

RGB output uses the Canon SensorInfo crop and as-shot gains, bilinear
interpolation and an approximate shared matrix. Pedestal is 512 on 80D
and 2048 otherwise. The white limit is 16383. Java returns linear RGB16.
Neither reader rotates CR2, applies lens profiles or reproduces Picture
Styles. Use the full mosaic for quantitative measurements.

## Implementation and checks

The [CR2 format notes](https://github.com/lclevy/canon_cr2/blob/main/readme.md)
and [container description](https://libopenraw.pages.freedesktop.org/formats/cr2/)
describe TIFF directories, the raw IFD pointer, SOF3 and tag 0xc640.
The implementation reuses Photographer's lossless JPEG predictors in scan
order, then maps the samples into sensor slices. The 7D test file includes
four scan components and a wider final slice. The synthetic 4×2 test has
two equal slices with all residuals +1. LibRaw was used for external
measurements and the [Bayer comparison](../../cr3-browser/bench/cr2/README.md).

The table compares the Natural preview to the embedded JPEG. Mean absolute
8-bit channel errors use area resizing to 240×160, before and after the
+0.45 EV adjustment. Geometry uses the median displacement of SIFT matches
retained by affine RANSAC at 1200×800. All four files were used during
development. This is a calibration check, not an independent accuracy estimate.

| raw.pixls.us ID | Camera | Before | After | Median displacement (px) |
|---|---|---:|---:|---:|
| 131 | 7D | 18.06 | 17.75 | 0.38 |
| 771 | 5D Mark III | 17.09 | 13.85 | 0.41 |
| 799 | 6D | 25.48 | 13.19 | 0.40 |
| 1294 | 80D | 16.56 | 15.43 | 1.63 |

## Gallery comparison

For each of the five original files, match preview and full development
separately to the embedded JPEG with SIFT at 1200×800, a 0.72 descriptor
ratio and 2 px affine RANSAC threshold. Fit each target axis to the
corresponding source axis with Regelsuche 0.5.5 CenteredLeastSquares.
The intercept is the mean residual. Normalize by width or height and store
the two slopes and offsets in comparison.js. The gallery clips to the
shared rectangle. No fitted transform applies to local files or RGB16 arrays.

Median inlier displacement in the preview fit fell from 26.00 to 0.18 px
for 4696 and from 18.89 to 0.21 px for 5634. These are fitted landmark
errors. Refit if changing the samples, sampling grid or lens geometry.

## Reusing memory

For repeated scans call `decoder.readMosaic(shortArray)` with exactly
`sensorWidth() * sensorHeight()` entries. Consume or copy the previous
frame before reuse. The input must stay open. The common predictor-1 path
reads the compressed data in 64 KiB blocks, retains only the first and
previous sample per component and writes directly into the requested
sensor slice. General predictors use the buffered fallback. An I/O error
can leave a partially written destination. See the [native comparison](../../cr3-browser/bench/cr2/README.md).
