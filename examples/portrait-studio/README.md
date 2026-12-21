# Hyperreal Portrait gallery and offline regression

Open **Portrait → Before and after gallery** in the built web app. Drag the divider or use the arrow keys. A and B isolate each side. Inspect the left ear and lips on the full frame and at detail scale. The JPEGs are display copies. The measurements below use the processor output before gallery compression.

## Attribution and permitted scope

**Infinite, 3D Head Scan**, Lee Perry-Smith / Infinite-Realities, based on the work at www.triplegangers.com. Converted by Morgan McGuire and Guedis Cardenas, adapted by Keijiro Takahashi. The [source distribution](https://github.com/keijiro/InfiniteScan/tree/150b6c46ebb6a011b93ed2e0fee9b612df78281b/Assets/InfiniteScan) explicitly covers the model and images under [CC BY 3.0](https://creativecommons.org/licenses/by/3.0/). See [the supplied notice](License.txt). The gallery and test JPEGs retain this credit and license. These media are separate from the software license. Retain the credit, license link and modification notice with reused renders.

Photographer adds a virtual camera, lights, material settings, simulated focus, exposure variants, fusion and JPEG encoding. The scan is third-party work. The subject has closed eyes and no visible hair to evaluate. Use this as a technical demonstration. No separate advertising release or endorsement was established. The CC license does not resolve all possible likeness rights.

The public [MFIFB](https://github.com/xingchenzhang/MFIFB) repository and [Stanford Lytro archive](https://lightfields.stanford.edu/LF2016.html) offer downloads. We did not establish a clear redistribution grant covering the underlying portrait images and derivative photographs. They remain external. The gallery links to the source files and opens two explicitly selected local PNGs. The page never fetches a portrait automatically or uploads selected files. Public sources checked on 2026-12-21.

## Running the tests

From the repository root with Java 25, run

```sh
mvn -pl face-analysis-core -am clean test -Dportrait.studio.export=true
```

[PortraitStudioTest](../../face-analysis-core/src/test/java/com/photographer/focusstack/face/analysis/PortraitStudioTest.java) runs by default without Blender, network access, a detector or a camera. The export flag also writes PNGs to `face-analysis-core/target/portrait-studio`. The test uses production PortraitFocusStack with fixed manually placed landmarks, 100% blend and the third image as the reference. This isolates fusion from automatic face detection. The first six JPEGs are at EV 0. The HDR run adds −1 and +1 EV at 780 mm. They come from the same linear render at this distance. Noise, motion and camera response across successive exposures are untested. The HDR control applies the same tone curve without the two extra exposures. The check verifies that they contribute and the output is 16-bit. It does not claim better colour or dynamic range.

The separately rendered pinhole view never participates in fusion. Mean absolute RGB errors in fixed 48 × 40 patches are in 8-bit levels. Thresholds allow for rendering and decoder variation. This is a fixed regression scene, not an independent population sample.

| Patch | Reference at 780 mm | Focus stack |
| --- | ---: | ---: |
| Nose | 5.29 | 3.50 |
| Left lid | 3.53 | 2.51 |
| Right lid | 3.49 | 3.49 |
| Mouth | 5.04 | 2.72 |
| Left ear | 8.43 | 5.06 |
| Right ear | 12.01 | 8.86 |

The far ear still has error. Boosting texture or tone changes brightness and can increase error. Local detail can include rendering noise.

## Rebuild the fixture set

Optional. The committed fixtures fix the inputs used by CI. From the repository root run with Blender 4.3.2 and ImageMagick 6. The third-party model is downloaded only by this explicit recipe.

```sh
set -eu
mkdir -p scan renders
BASE=https://raw.githubusercontent.com/keijiro/InfiniteScan/150b6c46ebb6a011b93ed2e0fee9b612df78281b/Assets/InfiniteScan
for file in Head.fbx License.txt Textures/bump-lowRes.png Textures/lambertian.jpg; do
  curl -fsSL "$BASE/$file" -o "scan/${file##*/}"
done
sha256sum -c examples/portrait-studio/SHA256SUMS
blender -b -t 8 --python-exit-code 1 -P examples/portrait-studio/render.py -- 0 1 2 3 4 5 6
FIX=face-analysis-core/src/test/resources/studio
GUI=frontend-web/public/assets/portrait-gallery
for file in renders/f?_0.png renders/f2_-1.png renders/f2_1.png; do
  convert "$file" -strip -sampling-factor 4:4:4 -quality 94 "$FIX/$(basename "$file" .png).jpg"
done
cp "$FIX"/f?_0.jpg "$GUI/"
mvn -pl face-analysis-core -am clean test -Dportrait.studio.export=true
for file in face-analysis-core/target/portrait-studio/*.png; do
  convert "$file" -strip -sampling-factor 4:4:4 -quality 96 "$GUI/$(basename "$file" .png).jpg"
done
```

Review changed images and errors before accepting new fixtures. Keep scan and renders outside version control.

## Optional public pair

If permitted, download [A](https://raw.githubusercontent.com/xingchenzhang/MFIFB/a3cc5104613c97c58e9c9f9da9fd075bd72c12f8/input/aymaz_01/aymaz_01_A.bmp) and [B](https://raw.githubusercontent.com/xingchenzhang/MFIFB/a3cc5104613c97c58e9c9f9da9fd075bd72c12f8/input/aymaz_01/aymaz_01_B.bmp). Run the following from the root after the test build. An explicit `--fetch-aymaz` instead of the two paths requests the pinned files from GitHub. Both modes validate SHA-256 before decoding.

```sh
java -cp face-analysis-core/target/classes examples/portrait-studio/AymazReplay.java /path/to/aymaz_01_A.bmp /path/to/aymaz_01_B.bmp
```

Select both resulting PNGs under **Public image pair**. This replay fixes the landmarks and uses B as reference. Only the two inputs and their derived images are needed locally. Do not commit the output directory. In the 24 × 16 right eye patch, MAE relative to A fell from 38.66 to 6.33. The left patch was unchanged. These compare to source patches with localized blur. They are not independent optical truth. See the [earlier multi-series replay](../../docs/portrait-focus-stack.md).
