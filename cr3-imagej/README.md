# RAW Importer (CR2/CR3)

This ImageJ and Fiji plugin opens supported Canon CR2 and CR3 files. Under
**File › Import**, choose the command matching your file and intended use.

| File | Original Bayer samples | Three 16-bit color channels |
|---|---|---|
| [CR2](#canon-cr2) | CR2 Sensor Data... | CR2 Color Image... (linear RGB) |
| [CR3](#open-a-color-image) | CR3 Sensor Data... | CR3 Color Image... (sRGB) |

Existing macros keep their command names. If you already use the **Canon CR3 Sensor Importer** update site, keep it enabled.

## Open a CR3 sensor image

Install the plugin and its decoder using the [Fiji installation and update-site instructions](../docs/cr3/fiji-update-site.md). Start Fiji with Java 21 or later. Choose **File › Import › CR3 Sensor Data...** and select a Canon CR3 file.

The command opens the original Bayer mosaic as one unsigned 16-bit plane. Fiji displays that plane in grayscale. Each pixel holds one camera sample at a red, green or blue sensor site. The import includes the margins and preserves the camera's numeric range and sensor coordinates. ImageJ's brightness and contrast controls adjust the display range independently of these values. Supported RAW and C-RAW configurations are listed in the [decoder guide](../docs/cr3/decoder.md).

**Image › Show Info...** displays the camera model and available sensor properties. `CR3.CFA` names the Bayer pattern at the sensor origin. `CR3.BitDepth` gives the recorded bit depth. `CR3.ActiveAreaLTRBInclusive` gives zero-based left, top, right and bottom coordinates, including both end pixels. `CR3.BlackLevelRGGB` and `CR3.WhiteBalanceGainRGGB` use camera channel order (red, green on a red row, green on a blue row, blue). `CR3.WhiteLevel` records the white level for the exposure. These values describe the uncorrected mosaic. No crop, rotation, interpolation, black-level adjustment or gain is applied.

An ImageJ macro can pass the path directly:

```ijm
run("CR3 Sensor Data...", "path=[/data/capture.cr3]");
```

For headless Java, `Cr3SensorImporter.open(Path)` returns an `ImagePlus` and propagates file and decoder errors.

```java
import com.photographer.focusstack.cr3.imagej.Cr3SensorImporter;
import ij.ImagePlus;
import java.nio.file.Path;

ImagePlus image = Cr3SensorImporter.open(Path.of("/data/capture.cr3"));
int sensorCode = image.getProcessor().get(100, 200);
```

## Open a color image

In **0.1.8 or later**, choose **File › Import › CR3 Color Image...** to develop the active area of a supported RAW or C-RAW capture into a three-channel, EXIF-oriented sRGB composite. The red, green and blue planes each store unsigned 16-bit values and share an initial display range of 0–65535. Version 0.1.11 also applies the supported lens and camera tone profiles by default, matching normal ImageIO RGB16 reads. [Profile coverage and independent controls](../docs/cr3/camera-rendering.md). RAW color rendering is experimental.

The [Groovy example](examples/open-cr3-color.groovy) offers the camera JPEG and the 16-bit RAW composite. A headless Java caller can read individual developed values directly:

```java
import com.photographer.focusstack.cr3.imagej.Cr3ColorImporter;
import ij.CompositeImage;
import java.nio.file.Path;

CompositeImage image = Cr3ColorImporter.open(Path.of("/data/capture.cr3"));
int green = image.getStack().getProcessor(2).get(100, 200);
```

ImageJ macros can call `run("CR3 Color Image...", "path=[/data/capture.cr3]");`.

## Open a burst

Choose **File › Import › CR3 Burst Sequence...** for a CR3 containing multiple
RAW samples. Select a track and an inclusive sample range. The first index is
zero and a last index of `-1` includes the final sample. Choose native 16-bit
sensor data for any supported track. Developed RGB16 requires the primary
track and compatible frames. The virtual stack keeps only the last requested
frame in memory. Keep the original file in place while the stack is open.

The three CR3 commands operate on Canon files. For DNG use the
[Java ImageIO reader](../docs/cr3/imageio.md#write-and-read-a-bayer-dng)
or the [browser package](../cr3-browser/README.md#dng).

## Local Lensfun directory

For both **CR3 Color Image** and developed **CR3 Burst Sequence**, set the JVM option `-Dphotographer.cr3.lensfun=/data/lensfun` before starting Fiji. Omit it for packaged defaults. The plugin loads one [local XML snapshot](../docs/cr3/camera-rendering.md#local-lensfun-xml) per invocation and writes catalog warnings to the ImageJ log. To choose a directory for just one import in the script editor, use Groovy.

```groovy
import com.photographer.focusstack.cr3.processing.LensSource
import com.photographer.focusstack.cr3.imagej.Cr3ColorImporter
import com.photographer.focusstack.cr3.imagej.Cr3SequenceImporter
import java.nio.file.Path

def profiles = LensSource.load(Path.of("/data/lensfun"))
Cr3ColorImporter.open(Path.of("/data/photo.cr3"), profiles).show()
Cr3SequenceImporter.openSequence(Path.of("/data/burst.cr3"), 0, 0, 2, true, profiles).show()
```

Before displaying a virtual RGB stack, the importer checks every selected frame. Different output dimensions require a uniform range. A missing or incompatible match alongside a corrected frame disables optics for the entire stack and logs the sample index. Focus-dependent shading may vary only when the common mapping and valid crop remain unchanged. Current burst files provide verified capture metadata for sample zero only. The importer never assigns its calibration to later samples. Native sensor stacks bypass this selection.

<a id="memory-use-in-018-development-builds"></a>

## Memory use

Both RAW menu commands use the decoder's `AUTO` memory policy. If the normal read exceeds its estimated Java heap budget, the decoder selects compact processing with an adapted worker limit. The sensor importer retains the same dense unsigned-short plane; its fallback reduces worker workspace. The RGB16 importer can also use compact development and in-place orientation. One line beginning `CR3 low-memory:` on standard error reports the limit for the read. The estimate is advisory: if even one worker exceeds the budget, the decoder still attempts that smallest configuration. Sensor codes, RGB16 precision, dimensions and orientation follow the same rules in either mode.

A sensor image keeps one unsigned-short plane (2 bytes per sensor site). For a normal full RGB16 read, the ImageJ stack adopts the decoder's three channel arrays (6 bytes per developed pixel). For example, the 5,496 × 3,668 G5 X Mark II color result retains about 115 MiB of pixel arrays. Codec workspaces, open images and ImageJ's composite display can require additional heap. Calling `open(Path)` lets a headless caller measure the planes without opening a window. See the [adapter ownership contract](../docs/developer/modules.md#imagej-adapter) and [reproducible full-file ImageIO measurements](../docs/cr3/optimization-2026-11-19/README.md).

Fiji runs these commands on Java 21 or later. Building the plugin from source requires JDK 25. The optional Java 25 vector backend accelerates the packed **RGB8** color matrix. The color menu uses the RGB16 pipeline and the sensor menu reads Bayer codes, so both work without a vector module flag.

## Verify an import against a reference

On the Fiji distribution of 12 November 2026 (ImageJ 2.18.0/1.54p and Java 21), the PowerShot G5 X Mark II sample matched all 20,894,720 LibRaw reference values and the EOS R ISO-low sample matched all 31,312,848. To repeat the comparison, choose the CR3 and its corresponding full-sensor TIFF.

```ijm
sample = File.openDialog("Choose the CR3 capture");
reference = File.openDialog("Choose its sensor reference TIFF");
run("CR3 Sensor Data...", "path=[" + sample + "]");
sensor = getImageID();
open(reference);
imageCalculator("Difference create 32-bit", sensor, getImageID());
getRawStatistics(count, mean, minimum, maximum);
print("Sensor sites: " + d2s(count, 0) + ", maximum absolute difference: " + maximum);
```

## Design follow-up measurements in Fiji

After installing this plugin, open **Plugins › Measurement Design**. The three commands also work with ordinary grayscale ImageJ images and stacks. Raw sensor codes from a CR3 sensor-plane import can be used when the threshold, sample error and acquisition geometry apply to those codes.

- **Particle Count Rechecks…** takes the current scalar plane, a raw threshold, a symmetric absolute error bound and 4- or 8-connectivity. A sample is foreground when its true value strictly exceeds the threshold. The command finds the minimum fixed set of individual foreground/background readings needed to determine the number of connected foreground components, assuming all threshold-ambiguous sites can vary independently. Each required pixel has a pair of masks that differ only at that pixel and give different counts. The optional histogram counts masks, not probabilities. Coupled groups may have at most 20 uncertain sites, with 100,000 uncertain sites total and a work budget. The optional TSV export enumerates at most 65,536 complete masks.
- **Discrete Projection Design…** takes row and column sums of a small binary grid. A current binary plane can prefill the sums. Supply permitted primitive directions and optionally earlier line readings. Coordinates start at the top left. For direction `dx:dy`, a line contains the cells satisfying `dx*y - dy*x = offset`. Each probe measures the number of occupied cells along one line. The result lists a smallest fixed set of equally costly additional probes distinguishing all feasible masks, or displays two masks still identical under every permitted probe. With four unit row and column sums, directions `1:-2 1:-1 1:1 1:2` and at least two cells per line, 24 feasible masks need four additional probes. Enter a subsequent reading as `dx:dy:offset:sum` and run again. The search accepts at most 63 cells, 512 feasible masks and 256 allowed lines. Search-budget exhaustion is reported separately.
- **Read Optical Marker Trace…** takes one registered grayscale plane per known symbol slot of a single-channel stack or time series. Select a fixed area ROI around the marker, or use the whole frame. The mean raw intensity at or below the guard maximum is skipped. Above the guard, a mean at or below the zero maximum means 0. A mean at or above the one minimum means 1. Intermediate or nonfinite means flag an ambiguous slot and withhold the trace. Repeated symbols retain their multiplicity. At thresholds 10, 70 and 100, means `5,45,60,155,5` produce `001`. Guard-only input yields the empty trace. Register frames and establish slot timing before running the command.

The public headless entry points are `ParticleRechecks.analyze`, `ProjectionDesign.solve` and `OpticalMarkerTrace.extract` in `com.photographer.focusstack.cr3.imagej.design`. Both design results export a UTF-8 TSV through the menu, or through `writeTable(Writer,…)` / `writeTable(Writer)` in Java. Its columns are `id`, `class`, `baseline`, then the integer-valued probes. A particle class is a component count. A projection class identifies the complete grid. The blank baseline means the supplied observations have already been used to restrict the hypotheses.

Starting with 0.1.13, **CR3 Color Image...** uses the camera pipeline for
upright primary frames with supported picture style and capture color data.
This can change colors and tone. Rotated or mirrored files retain EXIF-aware
development. A custom Lensfun catalog selects configurable processing.
For quantitative comparisons of unprocessed sensor codes use **CR3 Sensor Data...**.
The [full-import benchmark](../docs/cr3-benchmarking.md) times creation of the composite without a window.
Its JVM settings are optional experiments and are never applied by the plugin.

## Canon CR2

For [supported CR2 files](../docs/cr3/cr2.md), choose
**File › Import › CR2 Sensor Data...** for the full single-plane mosaic
or **CR2 Color Image...** for an active-area linear RGB16 composite.
Both preserve sensor orientation. Sensor properties include CR2.CameraModel,
CR2.CFA and CR2.BitDepth. These entries require matching versions of the
plugin and ImageIO library.
