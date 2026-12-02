# RAW frames and additional sensors

Open a completed job in the gallery and select a capture. Its RAW frame browser shows the available sensor tracks and five frame thumbnails at a time. Choose a frame for a larger preview. The gallery numbers frames from one, while API, CLI and filename sample indices start at zero. Select an ending frame to download a ZIP of up to 16 consecutive samples. A single selection downloads directly. The browser remembers the last viewed track and frame for each capture in the current tab.

The same **Inspect RAW frames** view is available beside a verified original in **Original import**, and beside CR3 captures in a **Capture recipes** run. These routes work from the retained local original without reconnecting the camera. An unsupported decoder layout does not prevent downloading the original file.

| Output | Data |
| --- | --- |
| Native TIFF | Single-band unsigned 16-bit mosaic with original sensor codes and optical black margins. Available for supported primary and additional layouts. |
| Encoded CRX | Byte-exact compressed payload of one selected sample, including its CRX directory. Keep the original CR3 for container metadata. Works even when the codec cannot develop the sample. |
| Calibrated DNG | Full primary sensor mosaic using the existing DNG writer and its validated geometry, color profile and measured CTMD calibration. Available for the first sample when those inputs pass validation. |
| Developed PNG / JPEG | Eight-bit primary RGB image. Nonzero frames use decoder development defaults where frame-specific metadata is unavailable. |

Additional sensor previews are grayscale visualizations scaled to the recorded bit depth. Primary browser previews use the selected RAW at a bounded sampling interval and omit lens correction. Download native TIFF to measure original samples.

## CLI and ImageJ

List sensor tracks, then inspect byte extents and optional media decode timestamps. Choose an existing track by its zero-based movie ordinal, including gaps for JPEG or CTMD tracks. For example, with a primary track numbered 2:

```sh
java -jar cr3-cli.jar list-tracks capture.cr3
java -jar cr3-cli.jar list-frames capture.cr3 2
java -jar cr3-cli.jar export-frames capture.cr3 2 0 0 TIFF output
java -jar cr3-cli.jar export-frames roll.cr3 2 3 6 CRX output
```

CLI exports up to 64 samples sequentially to a directory. Filenames include track and frame indices. Existing output files are preserved. Each successful frame is published after its writer closes. An error on a subsequent frame leaves the completed files available.

In ImageJ/Fiji, choose **File → Import → CR3 Burst Sequence…**, select the recorded track, output and inclusive zero-based range. The virtual stack holds at most one decoded frame in its own cache and reopens the source on demand. Keep the source in place while viewing it. Native data uses one channel and time points. Developed RGB uses red, green and blue channels per time point. Developed dimensions must match throughout the sequence. A native sequence retains the entire sensor including its margins.

## Integration and limits

ImageIO exposes primary samples as image indices. Existing explicit preview reads for JPEG-only files still use image zero. Secondary samples are available through `CanonCr3ImageReader.readSecondarySensor(track, sample)`. Core `selectFrame(i)` returns a view borrowing the owner's open input. Use one reader/decoder per concurrent caller. Only the original first-frame path supplies capture metadata, CTMD calibration and embedded JPEGs. No validated association exists for nonzero-frame metadata. Timing values describe the media timeline in track ticks.

Authenticated gallery endpoints are below `/api/v1/jobs/{id}/frames/{frameId}/raw-frames`. GET the base for a track catalog, `/samples?track=T&start=I&limit=N` for up to 32 sample offsets, sizes and timestamps, `/{index}/preview?track=T&size=960` for an indexed preview, and `/export?track=T&first=I&last=J&format=TIFF` for a file or ZIP. The job must contain the stored frame. No endpoint accepts a server file path. Web exports cap each request at 512 MiB estimated and delivered output, 16 samples and 100 million sensor pixels per decoded frame. Configured application decode budgets can impose smaller limits.

Imported and recipe originals expose the same operations at `/api/v1/imports/{id}/raw-frames` and `/api/v1/capture-recipes/runs/{runId}/frames/{frameId}/raw-frames`. These adapters verify the current user's ownership and, for recipes, frame membership before opening the source.

Web requests reserve shared processing capacity before opening or inspecting the file. Table-only inspection and CRX copying require 1 MiB and cap each source at 1,024 boxes and 4,096 samples. They skip cover images, CTBO and capture metadata. Catalogs request an 8 MiB reservation for calibration when available. Previews and developed exports release the table-only preflight before requesting one combined reservation for metadata and pixels. An oversized optional capture metadata block disables calibration. The standalone reader retains its larger sample-table limit.

The reader supports unfragmented `stsz`, `stsc`, `stco` or `co64` and optional `stts`/media timescale. Legacy files with one sample and one offset can omit `stsc`. Each addressed chunk must fit inside one actual media box. Sample descriptions beyond the first and fragmented tracks remain unsupported. The parser caps total samples at 262,144 per file. Timestamp `-1` denotes absent timing. An unknown timescale is zero.

Real-file qualification covers both native mosaics from one CC0 Canon EOS R crop Dual Pixel RAW original. All 24,806,400 sensor codes matched independent black-box references. Synthetic three-frame controls exercise burst addressing and region reads. An authentic camera-created burst roll and optical interpretation of the additional sensor remain unqualified. [Experiment and fixed references](../cr3-results/2026-12-01-raw-samples/README.md)
