# Install RAW Importer (CR2/CR3) in Fiji

Use Fiji with Java 21 or newer. Add the hosted update site to receive the importer and subsequent updates. For offline installation, obtain the two ZIPs from the project's GitHub release assets or the **cr3-fiji-distribution** Actions artifact. Access follows the repository's sharing settings. The workflow can also be run manually.

## Install from the hosted Fiji update site

If **Canon CR3 Sensor Importer** is already configured at the URL below, keep that entry and run **Help › Update...**. The plugin name changed. The update URL, JAR filenames and macro commands remain the same. Add the site only once.

1. Open **Help › Update... › Manage update sites › Add Unlisted Site**.
2. Enter **RAW Importer (CR2/CR3)** and the URL `https://carstenartur.github.io/Photographer/fiji/cr3/`.
3. Enable the site, close the site manager, apply the changes and restart Fiji.
4. Under **File › Import**, choose **CR2 Sensor Data...** or **CR3 Sensor Data...** for a mosaic, or the matching **Color Image...** command for RGB16. For later versions, run **Help › Update...** again.

The [published version](https://carstenartur.github.io/Photographer/fiji/cr3/version.txt) identifies the installed channel's current build. A version ending in `-SNAPSHOT` is a preview. Stable releases use the same URL and retain the timestamped updater history.

## Open a sensor image

Choose **File › Import › CR3 Sensor Data...** and select a CR3. To reproduce the example, open the repository fixture [sample-tele.cr3](../../canon-cr3-imageio/src/test/resources/samples/sample-tele.cr3). The importer opens the original Bayer mosaic in sensor coordinates and Fiji displays that plane in grayscale. In this PowerShot G5 X Mark II capture, the RGGB mosaic contains 14-bit sensor codes. ImageJ stores them in an unsigned 16-bit image measuring 5,632 × 3,710 pixels.

![ImageJ displaying the imported sample-tele.cr3 sensor plane at 16.7% zoom. The image window reports 5632 × 3710 pixels and 16-bit depth.](../screenshots/cr3-sensor-imagej.webp)

The screenshot uses **Image › Adjust › Brightness/Contrast... › Set** with a display minimum of **2048** and maximum of **6473**. Use **Reset** to restore the display range. Adjusting these limits preserves the pixel values for measurement. Leave **Apply** unused to preserve those values. Other exposures can need different display limits.

## CR2 imports in 0.1.13

Use **File › Import › CR2 Sensor Data...** for the original mosaic and
**File › Import › CR2 Color Image...** for the linear RGB16 composite.
Both keep sensor orientation. Linear values can appear darker than sRGB.
Use matching plugin and decoder versions from the update site.
See [supported CR2 layouts](cr2.md).

## Open a color image

Starting with 0.1.13, **CR3 Color Image...** uses the camera pipeline for
upright primary frames with supported picture style and capture color data.
This can change colors and tone. Rotated or mirrored files retain EXIF-aware
development. A custom Lensfun catalog selects configurable processing.
For quantitative comparisons of unprocessed sensor codes use **CR3 Sensor Data...**.
The [full-import benchmark](../cr3-benchmarking.md) times creation of the composite without a window.
Its JVM settings are optional experiments and are never applied by the plugin.

With **0.1.8 or later**, choose **File › Import › CR3 Color Image...** to develop a [supported RAW or C-RAW file](decoder.md). Fiji opens an RGB composite with three unsigned 16-bit channels. The importer crops to the active area, applies EXIF orientation and develops to sRGB. Each channel starts with the same 0–65535 display range. The rendering is experimental. For the camera's own rendering, choose the embedded JPEG in the script below.

| Import | Pixel values |
| --- | --- |
| **CR3 Sensor Data...** | One original camera code per Bayer site, including margins. A 14-bit code of 2857 stays 2857 in the 16-bit plane. |
| **CR3 Color Image...** (0.1.8+) | Three demosaiced, color-processed values per output pixel, quantized to 16 bits per channel. |
| Camera JPEG (script) | The camera's rendered, 8-bit-per-channel preview, when present. |

Open the [Groovy example](../../cr3-imagej/examples/open-cr3-color.groovy) in Fiji's Script Editor and select **Groovy**. Run it, choose a CR3 and select **Develop RAW to 16-bit RGB** for the three-channel composite. Leave that option cleared to open the camera JPEG. The update-site ZIP includes `open-cr3-color.groovy` at its root. The [hosted script](https://carstenartur.github.io/Photographer/fiji/cr3/open-cr3-color.groovy) follows the version on the update site. For an installation pinned to 0.1.7, use the [0.1.7 JPEG and RGB8 script](https://github.com/carstenartur/Photographer/blob/v0.1.7/docs/cr3/fiji-update-site.md#open-a-color-image).

For byte-preserving JPEG extraction in Java, use the [embedded-preview extractor](import.md#copy-the-cameras-embedded-jpeg-unchanged). The [ImageIO guide](imageio.md#read-parameters) describes the development controls.

## Open a burst sequence

In builds with **File › Import › CR3 Burst Sequence...**, select the RAW track
and the first and last sample indices. Indexing starts at zero. Use `-1` for
the last available sample. The importer opens a virtual stack and loads frames
on demand. Keep the file accessible. See [output and track choices](../../cr3-imagej/README.md#open-a-burst).
The CR3 menu commands do not handle DNG. The [ImageIO library](imageio.md#write-and-read-a-bayer-dng)
and [npm package](../../cr3-browser/README.md#dng) document their DNG support separately.

<a id="opening-large-captures-in-018-development-builds"></a>

## Opening large captures

The sensor and color commands use automatic heap planning. When the normal path fits the estimate, the decoder uses it. With limited headroom, the sensor importer keeps its single dense 16-bit plane and reduces worker workspace; the RGB16 importer can also use compact development and in-place orientation. The worker limit follows the estimated budget. A line beginning `CR3 low-memory:` appears **once per compact read on standard error**. Launching Fiji from a terminal makes this diagnostic visible. If even the one-worker estimate exceeds the budget, the decoder attempts the smallest configuration with one worker. The estimate is advisory and the final image must still fit. Successful compact reads keep the full resolution and sample precision.

The sensor window retains one 16-bit plane. The color window normally takes ownership of the three decoded 16-bit RGB planes. Fiji still needs heap to render the composite and keep other open images. If memory runs short, close images you no longer need or increase Fiji's maximum memory and restart. Java 21 supports both commands. Fiji builds with the vector-enabled codec can optionally accelerate eligible C-RAW imports in either menu command when Fiji runs on Java 25 with the Vector API module enabled. [JVM option and memory measurements](wavelet-simd-performance.md)

The [complete-import measurements](optimization-2026-11-19/README.md) time fresh ImageIO reads and report the corresponding JVM memory measurements. Opening and drawing the Fiji window is a separate host operation. The [installed-plugin QA](fiji-qa-2026-11-19/README.md) checks complete sensor and RGB16 outputs, constrained-heap imports, both menu commands and the interactive composite display.

## Install from the ZIP

Close Fiji. Extract `cr3-fiji-install.zip` into the Fiji application directory that contains `jars/` and `plugins/`. On macOS, open **Show Package Contents** to locate those folders. Merge the two directories with their existing counterparts. Restart Fiji and choose **File › Import › CR3 Sensor Data...**.

The archive installs one menu plugin and six CR3 libraries. Fiji supplies ImageJ and SLF4J. To uninstall a manual installation, remove the seven files listed in the ZIP and restart Fiji.

## Serve a local copy of the update site

Extract `cr3-fiji-update-site.zip` into a directory outside the Fiji installation. Its root contains `db.xml.gz`, `jars/` and `plugins/`. To try it on your own computer, start a local server in that directory:

```sh
python3 -m http.server 8765 --bind 127.0.0.1
```

Open **Help › Update... › Manage update sites › Add Unlisted Site**. Enter **RAW Importer (CR2/CR3)** and `http://127.0.0.1:8765/`, enable the site, close the site manager, apply changes and restart Fiji. The URL must point to the directory containing the database. For an existing hosted copy, use its HTTPS base URL. A GitHub release ZIP download is an archive, so extract and serve its contents before adding the site.

To receive later updates, keep the same base URL and run **Help › Update...** again after a new version is staged. For local testing, keep the server running whenever Fiji checks the site, or disable the site after installation.

## Build both archives

Use Maven 3.9.x, JDK 25, Python 3 and a Fiji installation with the ImageJ 2.x updater. Run from the repository root, setting the path to the Fiji directory that contains `db.xml.gz`:

```sh
mvn -pl cr3-imagej -am verify -Pfiji-update-site -Dfiji.directory=/path/to/Fiji
```

The profile stages the six CR3 runtime libraries at the plugin's Maven version. Fiji's updater stages the timestamped files, discovers their dependencies and builds the database. A second local installation downloads all seven files, compares their bytes with the site and checks their updater status. Find the site tree and both ZIPs in `target/cr3-fiji-site/`.

For the next release, reuse that output directory to extend its history. From a clean checkout, set `FIJI_PREVIOUS_SITE` to the previous release's **cr3-fiji-update-site.zip** before running Maven. Use `-Dfiji.site.output=/new/path` to choose a different output. For static hosting, copy the entire resulting `site/` tree, including old timestamped payloads, and replace `db.xml.gz` last. Contributors can also share the ZIP privately and use the local-server instructions above.

## Release publication

The regular release workflow verifies the executable `focusstack.jar` at the stable Maven tag and adds it to a GitHub release draft. The Fiji build tests the installed plugin and saves both ZIPs as an Actions artifact. The publication job compares the installer's seven JARs with their counterparts in the tagged update site. It checks the application SHA-256 and compares both uploaded ZIPs byte-for-byte before publishing the draft.

After publication, the workflow installs the released update-site ZIP under `fiji/cr3/` on the existing `gh-pages` branch. It preserves timestamped payloads from previous releases, requests a Pages build and checks anonymous downloads of the version file, database and all seven current JARs against the release bytes.

If an upload stops partway through, rerun the failed jobs in the original Actions run while its verified artifact is retained (seven days). The job compares existing draft assets and uploads the missing ZIPs. A complete pair already in the draft can also be recovered on a new run for the same release source. A conflicting asset stops publication. If the original pair has expired and rebuilding changes the bytes, use the retained original build output or issue a new release version.

To restore or verify the hosted Fiji site for a published stable release, run **CR3 Fiji distribution** on **main** and set `publish_existing_tag` to its exact tag. For example, run:

```sh
gh workflow run cr3-fiji-distribution.yml --ref main -f publish_existing_tag=v0.1.6
```

The workflow resolves the tag to its source commit, downloads both published ZIPs and tests the installed plugin on Java 21. It then verifies the pair, publishes the update site when it can extend the existing history and checks the anonymous downloads. A published release with missing or conflicting assets stops recovery. An empty input runs only the verification build.
