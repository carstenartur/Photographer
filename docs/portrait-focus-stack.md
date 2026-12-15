# Focus across a portrait

Use **Portrait → Stack focus across head** for 2–12 different focus positions. Keep the same framing, lighting and expression. For a live sitter, work quickly and support the camera. Include the nose tip, nearer and farther eyes, ears and hair in the sweep. Inspect the series for blinks, breathing and movement. For a changing expression use **Protect expression** in the [regular workflow](hyperreal-portrait.md).

1. Upload the series in order or select a completed job. Pick the expression to keep or leave **Auto** on. Set **Texture** and **Midtone light** to zero for comparison. Start with **Frame blend** at 100.
2. Select **Stack portrait**. Drag the divider and examine the eyes, eyelashes, mouth, ears and hairline at **Actual pixels**. Toggle **Hide markers** to inspect fine details.
3. Check all eight marker locations. Left and right refer to the displayed image. Ear, hair and chin positions are estimates. Select a feature and click the correct position, or focus the image placement control and use arrow keys. **Recheck** pins the reference and reruns the stack. A marker also affects local processing. Move it off the background. Positions need to stay within 16% of the eye spacing for eyes and mouth, 65% elsewhere.
4. Review the warnings. A weak, obscured or out-of-frame feature can remain unassessable. Capture missing focus positions where possible. If a candidate introduces double edges or an expression change, exclude it and rerun. Download both PNGs and the report to keep the marker decisions.

## What the checks mean

The reference fixes framing and colour. A facial landmark consistency check rejects incompatible poses. Local blocks compare the registered candidate and the unshifted one. A stronger brightness change is allowed when a blur at the same position explains most of the difference. Stricter checks lock the eye or mouth neighbourhood when the expression appears to change. These safeguards cannot reliably distinguish all blinks, movement, parallax, focus breathing or lighting changes.

Overlapping patches pick the strongest compatible local gradient after a noise correction. The processor feathers bounded luminance differences into a soft head mask. Pixels outside the mask come from the reference. This approximates the head and can miss outer hair or include some background. A previously blurred background stays blurred outside the mask. Only native size is supported.

The report compares each marker **before** texture and light adjustments against the best accepted input patch there. The strongest frame at a marker can differ from the winners of overlapping tiles.

| Report state | Interpretation |
| --- | --- |
| OUTSIDE / MOTION | Patch outside the image or fewer than two comparable observations, including rejected poses |
| LOW_DETAIL / NO_PEAK | Low signal or insufficient contrast between observations |
| SOFT | Fused patch below 90% of the strongest accepted local detail |
| RETAINED / IMPROVED | At least 90%, with IMPROVED requiring over 5% gain from the reference |

These thresholds are heuristics. All inputs can share blur, and noise may increase detail scores. Eight favourable checks cannot certify sharpness across the whole head. No missing detail is synthesized.

## Public replay

The optional replay covers eight subjects or scenes in automatic mode and with the first and last input pinned. The 24 runs reuse the same data. The test uses the local detector, full decoding and the production processor with finishing off and blend 100. It also runs the original protected mode on the two detailed examples. Data were used during development. This is an exploratory regression test.

- [MFIFB](https://github.com/xingchenzhang/MFIFB/tree/a3cc5104613c97c58e9c9f9da9fd075bd72c12f8/input) supplies five public multi-focus pairs. Aymaz 01 has visibly localized blur on opposite eyes. Treat it as a synthetic control. The other pairs include subject versus background focus and a challenging face with unstable landmarks. No physical portrait bracketing is assumed here.
- [Stanford Lytro Light Field Archive, People 7](https://lightfields.stanford.edu/people.html) supplies one real portrait. The example uses its decoded 14 × 14 angular grid. Circular shift-and-sum over 81 directions generates nine correlated 541 × 376 views at shears −0.8 to 0.8. The render uses bilinear interpolation and approximate gamma. This checks refocusing without inter-frame subject motion. Shears are uncalibrated.
- [Learning to Refocus](https://learn2refocus.github.io/) supplies two physical nine-position sweeps of figurines, scenes 6 and 7 from the [public sample manifest](../examples/focus-pilot/public-scenes.json). They add real focus changes on static objects. Performance on a moving human during a Canon lens sweep remains untested.

| Automatic run | Reference | Additional frames | Improved / retained | Uncertain out of 8 |
| --- | ---: | ---: | ---: | ---: |
| Aymaz 01 | 2 | 1 | 2 / 2 | 4 |
| Stanford People 7 | 5 | 5 | 1 / 7 | 0 |
| Lytro 07 | 1 | 0 | 0 / 5 | 3 |
| Tsai 03 | 1 | 0 | 0 / 7 | 1 |
| Tsai 04 | 1 | 1 | 0 / 7 | 1 |
| Aymaz 13 | 1 | 0 | 0 / 0 | 8 |
| Scene 6 | 7 | 5 | 0 / 5 | 3 |
| Scene 7 | 3 | 2 | 0 / 6 | 2 |

Aymaz 13 failed the pose check. Lytro 07 and Tsai 03 had no selected donor in auto. Scene 7 with the last input pinned rejected all eight candidates. Scene 6 with the first input pinned left six checks below the local peak. The detector can mistake hair or background texture for a check on an ear.

### Measurements independent of the selection score

The test measures hand-placed 24 × 16 patches with mean absolute error (MAE, 8-bit green or grayscale) and mean sum of absolute horizontal and vertical second differences (SML). These use fixed coordinates and comparison frames. The selection algorithm uses first differences. Comparison targets are inputs from the series, so the measurements test detail transfer and preservation. They do not establish optical ground truth or aesthetic quality.

| Aymaz 01 patch | Comparison | Reference MAE | Protected MAE | Stack MAE |
| --- | --- | ---: | ---: | ---: |
| Right eye, automatic reference B | A | 38.66 | 38.66 | 6.33 |
| Left eye, automatic reference B | B | 0 | 0 | 0 |
| Left eye, pinned reference A | B | 41.07 | 41.07 | 3.47 |
| Right eye, pinned reference A | A | 0 | 0 | 0 |

For the automatic right eye, SML rose from 2.40 to 69.50 against 69.52 in A. The outer hair remained partly blurred. On Stanford People 7 automatic selection kept frame 5 unchanged in six measured patches. With either extreme deliberately pinned, all twelve comparisons moved closer to the middle view. For the right eye with frame 1 pinned, MAE fell from 7.08 to 2.39. SML reached 5.83 against 7.48 in the middle view. Selecting a good reference still matters.

### Repeat locally

Use only data you may process. The following commands download public test data to a separate directory. No images are bundled or fetched by ordinary tests. Run from the repository root with Java 25, Maven, Python 3, curl and sha256sum. The existing scene fetcher checks the complete ten-scene sample.

```bash
set -eu
DATA=$(mktemp -d)
mkdir -p "$DATA/pairs"
BASE=https://raw.githubusercontent.com/xingchenzhang/MFIFB/a3cc5104613c97c58e9c9f9da9fd075bd72c12f8/input
for name in aymaz_01 aymaz_13 lytro_07 tsai_03 tsai_04; do
  case "$name" in aymaz*) ext=bmp ;; *) ext=jpg ;; esac
  for side in A B; do
    file="${name}_${side}.$ext"
    curl -fsSL "$BASE/$name/$file" -o "$DATA/pairs/$file"
  done
done
curl -fsSL https://lightfields.stanford.edu/images/people/raw/people_7_eslf.png -o "$DATA/st7"
(cd "$DATA" && sha256sum -c -) < examples/portrait-focus/SHA256SUMS
java -Xmx520m examples/portrait-focus/RefocusPeople.java "$DATA"
python3 scripts/fetch_focus_scenes.py "$DATA"
mvn -pl app -am test -Dtest=PortraitFocusReplayTest -Dsurefire.failIfNoSpecifiedTests=false \
  -Dportrait.focus.data="$DATA" -Djava.awt.headless=true
```

The two files under `app/target` are `portrait-focus.csv` (all runs) and `portrait-patches.csv` (selected patches for both modes). Pin 0 means auto. The Stanford series is labelled `st14` for the angular layout. Retain the data directory to rerun offline.
