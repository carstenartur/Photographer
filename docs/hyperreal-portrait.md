# Hyperreal Portrait

Use **Portrait** at `/portrait` to combine fine details from a short series while keeping one expression. The result is a photograph. The processor does not invent skin, eyelashes or brush strokes.

Open **Before and after gallery** to compare six rendered focus positions, tone mapping and HDR, or load a local benchmark pair. See the [studio reproduction guide and image credits](../examples/portrait-studio/README.md).

To photograph a new series with the camera, choose [Use camera · Focus + HDR](calibrated-portrait.md). Measure test exposures first, then capture and fuse a separate, shorter series.

For a steady pose at different focus distances, use [Stack focus across head](portrait-focus-stack.md). It can transfer matching detail even in eyes and lips. The workflow below describes the default **Protect expression** mode.

## First portrait

1. Start with three to five upright, nearly frontal frames of the same person. Keep framing, exposure, white balance and lighting steady. Upload matching JPEGs, PNGs or supported CR3 files. For larger sets, choose a completed **Job** with originals on the server. The default upload limit is 50 MB including multipart overhead.
2. Select the expression to keep. **Auto** favours detail in the weaker of the two eye patches. It can select a blink or noisy frame. Uploaded CR3 files show their position until development.
3. Start at native size. **Frame blend** controls the influence of matching observations. At zero you can work on a single frame. **Texture** adjusts fine and broader local contrast. **Midtone light** lifts or lowers middle tones. Set both to zero to judge fusion on its own.
4. Choose **Create portrait**. Drag the divider and select **Actual pixels**. Inspect the lids, lips, hairline and skin. If there are doubled contours, remove moving frames or reduce the blend. The frame list explains rejected inputs. A reference-only result can still include the requested texture and light adjustments.
5. Download the portrait PNG or **Both images + report**. The comparison image is the developed reference. Keep your original RAW files.

Run the service on a trusted machine. The browser sends the series to that server. Inference uses [bundled YuNet weights](../ai-vision/src/main/resources/com/photographer/focusstack/ai/local/YUNET-NOTICE.md) with no remote image service. Uploaded files and the ZIP are temporary and removed after the request. Existing jobs are read in place. The report omits filenames. Focus stacks include marker coordinates. The detector cannot verify identity. Only supply images of the same person with permission.

## Processing and limits for Protect expression

The detector supplies eyes, nose and mouth corners. An eligible reference needs at least 32 pixels between eyes. Multiple detected faces abort the request. Missing or unsuitable detections exclude candidate frames. Face detection can miss small, occluded or strongly rotated faces.

A similarity transform from the eyes is checked against the nose and mouth. Local block matches refine displacement with subpixel estimates. Weak matches, large changes and conflicting edges reduce or veto contributions. Texture-dependent weights favour a sharper compatible observation. Averaging may reduce independent noise. A feathered oval limits processing. The protected eye and mouth regions and pixels outside the oval come from the reference at native resolution. These geometric masks can miss anatomy and do not segment hair. The edge checks cannot guarantee a ghost-free portrait.

Experimental **2×** requires at least three frames and two different dominant non-integer half-pixel shift classes among contributing frames. It weights registered observations by proximity to sensor sample centres. Regions without support use interpolated reference values. The output has twice the width and height. Optical resolution gain is uncertain. Use native size if the estimator refuses the series.

## HTTP interface

Send authenticated multipart `POST /api/v1/analysis/hyperreal-portrait`.

| Form field | Meaning | Default |
| --- | --- | --- |
| `frames` or `jobId` | Repeat `frames` in order or supply one stored job ID | Required |
| `reference` | One-based position, zero for automatic | 0 |
| `texture` | 0–100 | 35 |
| `light` | −50–50 | 0 |
| `blend` | 0–100 | 70 |
| `doubleSize` | Experimental 2× output, requires positive blend | false |
| `focusStack` | Stack 2–12 focus positions at native size with positive blend. The web form starts this mode at 100 | false |
| `targets` | Optional stack markers for a pinned reference, e.g. `HAIR,320,60&#124;LEFT_EAR,200,210` in original image pixels | empty |

Supply 1–12 originals with identical developed dimensions of at least 64 pixels per side. Use one source type, either RAW or raster. RAW requires full development. Rotate raster files upright before upload and use opaque images. The 32 MP output cap and shared decode budget both apply. A large native capture may fit while 2× exceeds the budget. The browser must also hold the ZIP and both decoded images.

The response is a non-cacheable ZIP with `reference.png`, `portrait.png` and `report.json`. Both modes use RGB16 for CR3 and 16-bit sRGB reference images. The ZIP then includes `portrait.tiff` as well. Use consistent input depths. Registration, masks and quality scores use 8-bit previews. The renderer samples the original channels for blending and export. JPEG inputs retain the 8-bit path. The report records positions, eye scores, per-frame decisions, settings, source and output size. `blendedPixels` counts output locations with accepted samples, even if they round to the same value. `rejectedEdges` counts individual conflicting observations. `rejectedChanges` counts output locations exceeding the fusion limit. `clippedPixels` counts locations requiring channel clamping. For a focus stack, `blendedPixels` instead counts pixels actually changed before finishing, `rejectedChanges` counts excluded tile observations, and `rejectedEdges` is unused. The eight `focusAreas` entries include marker coordinates, radius, state, best frame, comparable count and relative detail values. Use the returned area names in `targets`, separated by a vertical bar between entries. None of these counters measures aesthetic quality.

## Reproduce the offline evaluation

Use data you have permission to process. No portraits or derived crops are bundled. Ordinary tests have no download step.

- Obtain [FEI Face Database](https://fei.edu.br/~cet/facedatabase.html) original images part 1 for research only. Respect the restriction on redistribution. See C. E. Thomaz and G. A. Giraldi, [Image and Vision Computing 28, 902–913 (2010)](https://doi.org/10.1016/j.imavis.2009.11.005). Put the flat JPEGs under `$DATA/fei/`. The input ZIP SHA-256 is `1d0b0ebe94278a5677edc450251f91450dadb821d9774edc111ad1be0e7475ed`.
- Place the four [OpenFace sample clips](https://github.com/TadasBaltrusaitis/OpenFace/tree/3d4b5cf8d96138be42bed229447f36cbb09a5a29/samples) in `$DATA`. Run the following in a fresh directory layout from the repository root with an absolute DATA path. The original run used FFmpeg 7.1.6 and JDK 25.

```bash
for clip in default.wmv changeLighting.wmv 2015-10-15-15-14.avi multi_face.avi; do
  mkdir -p "$DATA/${clip%.*}"
  ffmpeg -loglevel error -i "$DATA/$clip" \
    -vf "select='between(n,12,16)+between(n,52,56)+between(n,92,96)'" \
    -fps_mode passthrough -threads 1 "$DATA/${clip%.*}/%02d.png"
done
mvn -pl app -am test -Dtest=PortraitReplayTest -Dsurefire.failIfNoSpecifiedTests=false \
  -Dportrait.data="$DATA" -Djava.awt.headless=true
```

The test writes `app/target/portrait-replay.csv`. FEI subjects 1–10 were used for development. Subjects 11–50 were held back. Order is 11, 12, 13, 14, 05 per person with frame 11 pinned. Tests check four 50 × 50 corner blocks and, for subjects 11–15, three manually located 16 × 10 eye and mouth patches per portrait. Video windows use automatic selection. The short lighting clip supplies only two windows.

Three controlled trials per person start from the decoded reference with texture and light off. Compare mean squared error over RGB channels in the fixed 200 × 220 rectangle starting at (220, 120), including protected regions. The noise trial uses five independent noisy copies (Gaussian standard deviation 6, 8-bit). The blur trial pairs a 3 × 3 box-blurred reference with one sharp copy. The 2× trial splits four parity grids from the original and compares reconstruction with bilinear enlargement of the first grid. These are controlled degradations. The real series vary in expression, pose and lighting and provide no ideal sharp target or calibrated focus sweep.

## Results on 15 December 2026

All 40 held-out FEI series produced a native portrait. In 39 series at least one additional frame contributed (91 of 160 candidates overall). One used only the reference and finishing controls. All 400,000 corner pixels and 2,400 manually marked pixels matched their reference in RGB. There were 33 output pixels with channel clamping. The eight single-person video windows each used additional frames. All three group windows failed with a multiple-face warning. Windows from a clip are correlated.

| Controlled trial on subjects 11–50 | Outputs | Mean RGB MSE before | Mean RGB MSE after | Reduction |
| --- | ---: | ---: | ---: | ---: |
| Independent noise | 40/40 | 35.879 | 25.177 | 29.8% |
| Blurred reference | 40/40 | 3.696 | 2.997 | 18.9% |
| Half-pixel grids against bilinear enlargement | 39/40 | 3.997 | 3.443 | 13.9% |

The shift gate rejected one controlled 2× series. The 2× comparison includes only the 39 accepted pairs. Each accepted trial lowered the patch error. FEI pictures are 640 × 480. These results do not establish the perceived quality of the finish, performance on other populations or an optical improvement with a Canon camera.
