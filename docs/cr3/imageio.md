# Read CR3 files with Java ImageIO

Since 0.1.9, `ImageIO.read(file)` develops the full-resolution CR3 RAW or C-RAW into three unsigned 16-bit sRGB channels. Open an explicit reader to select the embedded JPEG, get the original Bayer values, or configure RAW development.

Starting with 0.1.13, a full default read of the primary frame uses
the same camera processing as `decodeCameraSrgb16(null, 0)` and the npm
sRGB16 path when the capture has EXIF orientation 1, supported camera and
picture style, and capture color data. The camera pipeline applies the sRGB
transfer after optical correction and tone mapping. Color and tone values
can differ from earlier ImageIO output. Rotated or reflected frames retain
the orientation-aware renderer. Explicit options, region reads, subsampling
and supplied destinations retain configurable processing.

To reproduce the earlier development or match a region to a full frame,
use the same explicit options for both reads.

```java
var param = new CanonCr3ImageReadParam();
param.setDecodeOptions(Cr3DecodeOptions.cameraRendered());
BufferedImage image = reader.read(0, param);
```

RAW development uses the as-shot white balance when the capture contains supported CTMD ColorData. The current development version also applies supported lens correction and camera tone profiles by default; either stage can be disabled. Its color reproduction is experimental. The embedded JPEG shows the camera’s own rendering, including the picture style and any corrections it applied. [Compare RGB16 with the JPEG from the same exposure](camera-jpeg-comparison.md) · [Measure RGB16 color with a physical chart](color-chart-validation.md)

| Output | ImageIO call for image index `0` | Result |
|---|---|---|
| 16-bit sRGB (default since 0.1.9) | `ImageIO.read(file)` or `reader.read(0)` | Demosaiced color at active-area resolution with EXIF orientation. The current development version includes supported lens and camera tone profiles. [Coverage and measurements](camera-rendering.md) |
| Neutral 16-bit sRGB | On the default parameters, set `param.getDecodeOptions().applyLensCorrection(false).applyCameraTone(false)`, then call `reader.read(0, param)`. | Keeps white balance, color conversion and the sRGB transfer while disabling the optical profiles and photographic tone curve. |
| 8-bit sRGB | Set `param.getDecodeOptions().bitDepth(Cr3DecodeOptions.BitDepth.EIGHT)`, then call `reader.read(0, param)`. | The same crop and orientation at eight bits per channel. |
| The camera preview | `reader.read(0, param)` with `param.setPreviewOnly(true)` | Decoded embedded JPEG pixels at the camera preview's dimensions. |
| A thumbnail | `reader.getNumThumbnails(0)`, then `reader.readThumbnail(0, 0)` if present | The separately embedded JPEG thumbnail. A CR3 can have none. |
| A scaled Bayer mosaic | `reader.readRaster(0, null)` or `rawLinear()` | One unsigned 16-bit band, cropped to the active area with black-level adjustment by default. |
| Native sensor codes | `reader.readRaster(0, param)` with `rawSensor()` | One unsigned 16-bit band in the camera's sample units, including optical-black margins. |
| Exact JPEG file for export | [Copy the camera’s embedded JPEG unchanged](import.md#copy-the-cameras-embedded-jpeg-unchanged) | Original compressed bytes, including the camera’s JPEG encoding. |
| Camera and capture information | `reader.getImageMetadata(0)` | Read-only native metadata, when available. |

**Current development change.** Normal processed RAW reads now include the supported optical profiles and camera tone curve. Existing applications that require the earlier neutral rendering should explicitly disable `applyLensCorrection` and `applyCameraTone`. The same controls apply to RGB8 and RGB16. Linear RGB skips the display tone curve; native sensor and Bayer reads retain their original values and geometry.

**Upgrading from 0.1.8.** The standard read changes from RGB8 to RGB16. For code that needs packed eight-bit pixels, select RGB8 explicitly. Version 0.1.8 already supports RGB16 through `param.setDecodeOptions(Cr3DecodeOptions.rawProcessed().bitDepth(Cr3DecodeOptions.BitDepth.SIXTEEN))`.

**Upgrading from 0.1.5.** Starting with 0.1.6, the standard read develops RAW. Pass `setPreviewOnly(true)` to keep the camera-rendered JPEG behavior.

**Upgrading from 0.1.7.** With 0.1.8 or later, selecting `SIXTEEN` produces three unsigned 16-bit RGB bands. In 0.1.7 the same option produces 8-bit RGB. [0.1.8 changes and compatibility](../releases/0.1.8.md)

The stream-origin, preview-toggle, Bayer destination validation and metadata schema behavior described below is available starting with [0.1.7](../releases/0.1.7.md).

A missing, unsupported, or unreadable RAW track causes an `IOException` on a RAW read. Applications can explicitly request the embedded JPEG when one is present. See [verified camera coverage](camera-coverage.md) for tested RAW and C-RAW modes, and the [decoder](decoder.md) for layout limits.

## Maven setup

ImageIO comes with the JDK. The examples target Java 21 or newer. Version 0.1.9 introduced RGB16 from the one-line read. Build the current checkout to try direct RGB16 destination reuse. Version 0.1.8 uses the explicit RGB16 option above. Check the [release channel](../cr3-maven-central.md#resolve-a-released-version) for published availability, or use the [local build](#use-a-local-build) before publication. For the published release, this direct dependency resolves the decoder and its runtime dependencies from Maven Central:

```xml
<dependency>
  <groupId>io.github.carstenartur</groupId>
  <artifactId>cr3-imageio</artifactId>
  <version>0.1.8</version>
</dependency>
```

### Run the minimal example

The standalone example consists of a [pom.xml](../../examples/cr3-imageio/pom.xml) and [SensorValues.java](../../examples/cr3-imageio/src/main/java/SensorValues.java). It reads the original Bayer samples with `readRaster(0, param)` and `rawSensor()`, then counts how many different values occur in the image.

From `examples/cr3-imageio`, run it with Maven and a JDK 21 or newer. This command uses the [PowerShot G5 X Mark II sample](../../canon-cr3-imageio/src/test/resources/samples/sample.cr3) from the checkout. Replace its path to read your own photo.

```sh
mvn -q compile org.codehaus.mojo:exec-maven-plugin:3.6.4:java \
  -Dexec.mainClass=SensorValues \
  -Dexec.args=../../canon-cr3-imageio/src/test/resources/samples/sample.cr3
```

```text
5632 x 3710 Bayer mosaic, 1584 distinct sensor values, maximum 3512
```

An 8-bit sample can represent 256 distinct values. This exposure uses 1,584 of the possible 16,384 codes of its 14-bit sensor data. Java stores each decoded code in an unsigned 16-bit raster sample.

### Use a local build

To test a local build instead, run the following commands in a Photographer checkout with JDK 25 and Maven 3.9+. Use the printed revision as the dependency version (the `cr3.version` property in the example POM).

```sh
mvn -B -pl canon-cr3-imageio -am install -DskipTests
mvn -q -N help:evaluate -Dexpression=revision -DforceStdout
```

[Verify the released Maven libraries](../cr3-maven-central.md#resolve-a-released-version)

### Optional SIMD color matrix on JDK 25

Starting with 0.1.8, the normal processing JAR includes the Java 25 Vector API implementation of the packed 8-bit RAW-to-RGB color matrix as a versioned class. Add `--add-modules=jdk.incubator.vector` to the JDK 25 application launch to enable it. The base classes remain compatible with Java 21. The same JAR uses the scalar path on other Java versions, with the module disabled, or when packed rows or 256-bit vectors are unavailable. RGB16 development uses its separate exact processing path.

The normal JMH distribution also includes this implementation. Building requires JDK 25; `-Pcr3-vector` additionally runs processing unit tests with vectors enabled. Packaged-artifact integration tests exercise both enabled and disabled launches during `verify`.

See the [complete-import measurements](optimization-2026-11-19/README.md) for the measured effect of this option, exact RGB16 quantization and adaptive compact processing, including raw records and reproduction commands.

```sh
mvn -B -Pbenchmarks -pl canon-cr3-benchmark -am -DskipTests package
java --add-modules=jdk.incubator.vector \
  -Dsamples.dir=canon-cr3-imageio/src/test/resources/samples \
  -jar canon-cr3-benchmark/target/benchmarks.jar Cr3RawProcessedBenchmark
```

### Optional SIMD C-RAW wavelet lifting on JDK 25

The codec in 0.1.9 includes a separate Vector API implementation
for horizontal C-RAW wavelet reconstruction. It serves native Bayer and
developed RGB imports that use the eligible C-RAW decoder paths. The same
startup option, `--add-modules=jdk.incubator.vector`, enables automatic kernel
selection on JDK 25 with at least 256-bit integer vectors. ImageIO parameters
stay the same. The Java 21-compatible scalar implementation handles the
module-disabled case, other Java versions and unsupported vector hardware.

A standalone launcher can supply the option automatically. When the reader
is embedded in another application, including Fiji, set the option on that
application's JVM. See the [C-RAW SIMD benchmark](wavelet-simd-performance.md)
for the exact output checks and memory measurements.

## Load the full-resolution color image

Given a `java.io.File file`, read the developed image in a method that can throw `IOException`.

```java
var image = javax.imageio.ImageIO.read(file);
if (image == null) {
    throw new java.io.IOException("No installed ImageIO reader recognized " + file);
}
```

Read a full-precision channel with `image.getRaster().getSample(x, y, band)`, where bands 0, 1 and 2 are red, green and blue. `image.getRGB(x, y)` converts to eight bits per channel.

The JAR registers its reader through `META-INF/services/javax.imageio.spi.ImageReaderSpi`. Keep that entry when assembling a shaded JAR. The provider detects CR3 by inspecting the stream and also advertises the format name `cr3`, suffix `cr3`, and MIME type `image/x-canon-cr3`.

## Quick preview

With a `CanonCr3ImageReader` opened as shown below, select the camera JPEG explicitly.

```java
var previewParam = reader.getDefaultReadParam();
previewParam.setPreviewOnly(true);
var preview = reader.read(0, previewParam);
```

## Run a selected read mode

Save this class as `src/main/java/ReadCr3.java`. It opens the file once, selects the CR3 provider even if other ImageIO plug-ins are present, and reads only the requested output.

```java
import com.photographer.focusstack.cr3.decode.Cr3DecodeOptions;
import com.photographer.focusstack.cr3.imageio.CanonCr3ImageReader;
import com.photographer.focusstack.cr3.imageio.Cr3ImageMetadata;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import javax.imageio.ImageIO;
import javax.imageio.stream.FileImageInputStream;
import javax.imageio.stream.ImageInputStream;

public class ReadCr3 {
    public static void main(String[] args) throws IOException {
        if (args.length != 2) {
            throw new IllegalArgumentException("Usage: ReadCr3 <file.cr3> <mode>");
        }
        try (var input = new FileImageInputStream(new File(args[0]))) {
            var reader = findReader(input);
            try {
                reader.setInput(input);
                var param = reader.getDefaultReadParam();
                switch (args[1]) {
                    case "preview" -> {
                        param.setPreviewOnly(true);
                        describe(reader.read(0, param));
                    }
                    case "thumbnail" -> {
                        if (reader.getNumThumbnails(0) > 0) {
                            describe(reader.readThumbnail(0, 0));
                        } else {
                            System.out.println("No embedded thumbnail");
                        }
                    }
                    case "rgb" -> describe(reader.read(0));
                    case "neutral" -> {
                        param.getDecodeOptions().applyLensCorrection(false).applyCameraTone(false);
                        describe(reader.read(0, param));
                    }
                    case "camera" -> {
                        param.setDecodeOptions(Cr3DecodeOptions.cameraRendered());
                        describe(reader.read(0, param));
                    }
                    case "rgb8" -> {
                        param.getDecodeOptions().bitDepth(Cr3DecodeOptions.BitDepth.EIGHT);
                        describe(reader.read(0, param));
                    }
                    case "rgb16" -> {
                        param.setDecodeOptions(Cr3DecodeOptions.rawProcessed()
                                .bitDepth(Cr3DecodeOptions.BitDepth.SIXTEEN));
                        var rgb = reader.read(0, param).getRaster();
                        System.out.printf("First RGB pixel: %d, %d, %d%n",
                                rgb.getSample(0, 0, 0), rgb.getSample(0, 0, 1), rgb.getSample(0, 0, 2));
                    }
                    case "linear", "sensor", "patch" -> {
                        param.setDecodeOptions(args[1].equals("linear")
                                ? Cr3DecodeOptions.rawLinear() : Cr3DecodeOptions.rawSensor());
                        if (args[1].equals("patch")) {
                            param.setSourceRegion(new Rectangle(160, 64, 64, 64));
                        }
                        var samples = reader.readRaster(0, param);
                        System.out.printf("%d x %d, first Bayer value %d%n",
                                samples.getWidth(), samples.getHeight(), samples.getSample(0, 0, 0));
                    }
                    case "metadata" -> {
                        if (reader.getImageMetadata(0) instanceof Cr3ImageMetadata metadata) {
                            var camera = metadata.getCr3Metadata();
                            System.out.printf("%s, sensor %d x %d, %d bits%n",
                                    camera.cameraModel(), camera.sensorWidth(), camera.sensorHeight(),
                                    camera.bitDepth());
                        } else {
                            System.out.println("No CR3 image metadata");
                        }
                    }
                    default -> throw new IllegalArgumentException("Unknown mode: " + args[1]);
                }
            } finally {
                reader.dispose();
            }
        }
    }

    static CanonCr3ImageReader findReader(ImageInputStream input) throws IOException {
        var readers = ImageIO.getImageReaders(input);
        while (readers.hasNext()) {
            var candidate = readers.next();
            if (candidate instanceof CanonCr3ImageReader cr3) {
                return cr3;
            }
            candidate.dispose();
        }
        throw new IOException("The CR3 provider is absent or did not recognize this input");
    }

    static void describe(BufferedImage image) {
        System.out.printf("%d x %d, %d bands%n",
                image.getWidth(), image.getHeight(), image.getRaster().getNumBands());
    }
}
```

Build the example in its project directory and run it with the path to a CR3 file.

```shell
mvn compile org.apache.maven.plugins:maven-dependency-plugin:3.11.0:copy-dependencies
java -cp "target/classes:target/dependency/*" ReadCr3 "/path/to/photo.cr3" rgb
```

On Windows, separate the classpath entries with a semicolon, as in `"target/classes;target/dependency/*"`. Replace `rgb` with `camera`, `rgb8`, `rgb16`, `preview`, `thumbnail`, `linear`, `sensor`, `patch` or `metadata`. The patch example samples a 64 × 64 rectangle starting at sensor position (160, 64). Use a separate reader and stream for each concurrent import.

## Read parameters

Get a fresh `CanonCr3ImageReadParam` from `reader.getDefaultReadParam()` and pass it to `reader.read(0, param)` or `reader.readRaster(0, param)`. To keep the 16-bit ImageIO default when changing settings such as worker count, modify `param.getDecodeOptions()` in place. Explicitly supplying the core preset `Cr3DecodeOptions.rawProcessed()` selects its eight-bit default.

| Setting | Effect |
|---|---|
| `param.setPreviewOnly(true)` | Selects the embedded JPEG for `read`. Setting it back to `false` restores the latest options supplied through `setDecodeOptions`. |
| `Cr3DecodeOptions.defaults().outputMode(Cr3DecodeOptions.OutputMode.THUMBNAIL)` | Selects the embedded thumbnail through `read(0, param)`. This also allows standard region and subsampling parameters on the thumbnail. |
| `cropToActiveArea(boolean)`, `applyBlackLevel(boolean)` | Both default to `true` in `rawProcessed()` and `rawLinear()`. Disable both in linear mode to scale the full sensor mosaic to 16 bits. Native sensor mode always preserves full-sensor coordinates and unadjusted codes. |
| `applyWhiteBalance(boolean)`, `applyColorMatrix(boolean)`, `applySrgbConversion(boolean)` | These three RGB processing stages are enabled by default in `rawProcessed()`. They can be disabled independently. JPEG and Bayer reads bypass these stages. |
| `applyLensCorrection(boolean)`, `applyCameraTone(boolean)` | Optical correction and photographic tone are both enabled by default for processed RAW. Disable either with `false`; disable both for the earlier neutral rendering. `cameraRendered()` explicitly selects the configurable renderer used by earlier ImageIO versions. Tone applies to display-encoded output. Lens geometry and shading also apply to linear RGB when enabled. [Profile selection and sampling](camera-rendering.md) |
| `lensShadingStrength(double)` | Controls the applied share of the profile’s gain from 0 to 1 when lens correction is enabled. The default is 1. The same framing, distortion and color-fringe correction apply at every strength. |
| `bitDepth(...)` | The ImageIO default is 16 bits per channel since 0.1.9. Select `BitDepth.EIGHT` for RGB8. Starting with 0.1.8, `BitDepth.SIXTEEN` retains precision through demosaicing and color processing, then quantizes to 0–65535 per channel. The default is sRGB. Add `applySrgbConversion(false)` for linear RGB. For either encoding, use `image.getRaster().getSample(x, y, band)` to read a full channel value. `getRGB` produces an 8-bit-per-channel display value. |
| `maxWorkers(int)` | Per-import upper limit for RAW stages. The default `0` uses the processors available to the JVM, `1` requests sequential processing, and a positive value caps parallelism within the shared worker pool. Negative values throw `IllegalArgumentException`. |

`readRaster` always returns Bayer samples. A preview, thumbnail or processed-RGB option passed to `readRaster` selects the **linear** Bayer path, carrying over the crop, black-level and worker settings. Use `read` for JPEG or RGB pixels. Both Bayer modes also work with `read` if a `BufferedImage` is more convenient. In linear mode the adjustment subtracts the decoder's default pedestal, clamps at zero, and scales using the sensor's nominal maximum. Use `rawSensor()` to compare original values across exposures.

## Standard ImageIO regions and destinations

- When supplying an `ImageInputStream`, position it at the first CR3 box before discovering or using the reader. The CR3 probe preserves the stream position and byte order.
- `param.setSourceRegion(rectangle)` uses the selected image's coordinates. With `rawSensor()`, (0, 0) is the sensor origin. For cropped `rawLinear()`, (0, 0) is the active-area origin. Processed RGB uses the EXIF-oriented output's coordinates.
- `param.setSourceSubsampling(2, 2, 0, 0)` keeps every second row and column. On a Bayer mosaic this selects a single color-filter phase. The CRX decoder reads the required tile planes up to the last needed row, including the preceding rows that supply prediction state. For RGB8 and RGB16 without a matching enabled optical profile, the reader interpolates and stores only the selected output pixels using their full-resolution Bayer neighbors and the same optical-black calibration as a full read. With an active lens profile, sRGB16 reads remap the requested grid in full-field coordinates. Small regions can reduce source development as well. A subsampled view of the entire image still needs full source development. RGB8 and linear RGB retain full-field correction. [Optical processing and workspace](decoder.md#optical-correction-and-camera-tone) JPEG regions are selected from the decoded preview or thumbnail.
- `read` supports destination images, destination types, destination offsets and band selection. A supplied Bayer destination must have unsigned 16-bit storage for the selected band. The reader rejects an incompatible band before writing samples. A compatible `TYPE_USHORT_GRAY` image can receive samples directly at the requested physical offset. A failed decode can leave that destination partially filled. `readRaster` returns a new single-band raster and uses the destination offset as its logical origin. It ignores the destination image and destination type. Use `getMinX()` and `getMinY()` when reading a translated raster.
- For 16-bit RGB, a destination must store 16 significant bits in every selected unsigned-short band, in both the raster and its color model. For example, set `setSourceBands(new int[]{1})` to copy green into a `TYPE_USHORT_GRAY` destination. A packed 8-bit RGB or 5/6/5-bit destination is rejected before writing. For a full RGB read, a supplied image or requested destination type must use the sRGB or linear RGB color space matching the processing options.
- Starting with 0.1.8, selecting an advertised 16-bit RGB destination through a standard `ImageReadParam` also selects its depth and color encoding. This works with `setDestinationType` and `setDestination`. A default `CanonCr3ImageReadParam` also accepts an eight-bit RGB destination to select RGB8. Other processing settings, including crop and worker limits, are retained. Calling `setDecodeOptions` makes those explicit options authoritative; changing the output mode, depth or encoding through the mutable `getDecodeOptions()` also preserves that choice. Conflicting RGB destinations are rejected before decoding. Destination negotiation leaves the caller's options unchanged.
- Full-frame RGB reads can use an explicitly supplied image as working storage. Packed RGB8 accepts a dedicated `TYPE_INT_RGB` image on supported orientations. The current checkout also accepts three-bank RGB16 images for all EXIF orientations. [Reuse an RGB16 destination](#reuse-an-rgb16-destination)
- `reader.getWidth(0)`, `getHeight(0)` and the first entry from `getImageTypes(0)` describe the default developed RAW image. Inspect the returned preview or Bayer raster for its own dimensions. The metadata tree also exposes sensor and visible dimensions, orientation and capture information. Access it with `metadata.getAsTree(Cr3ImageMetadata.NATIVE_FORMAT_NAME)` and query its schema with `metadata.getMetadataFormat(Cr3ImageMetadata.NATIVE_FORMAT_NAME)`. GPS and crop nodes depend on the file.

See [complete-import timings and heap measurements](rgb-subsampling-performance.md)
for RGB reads with source sampling.

### Reuse an RGB16 destination

For a series of supported RAW or C-RAW files, allocate an image from the reader's advertised RGB16 type and pass it to successive full-resolution reads. With `setUseDestinationAsWorkspace(true)`, the reader develops all three channels directly into those arrays. Its default parameters infer sRGB or linear RGB from the destination's color model. When supplying explicit decode options, select `BitDepth.SIXTEEN` and set `applySrgbConversion` to match that encoding.

Add these methods to the `ReadCr3` example above. Call `readSeries(files, false)` for sRGB or `readSeries(files, true)` for linear RGB. The loop reuses the image while the oriented dimensions match and creates a new one when they change.

```java
static void readSeries(File[] files, boolean linear) throws IOException {
    BufferedImage target = null;
    for (File file : files) {
        try (var input = new FileImageInputStream(file)) {
            var reader = findReader(input);
            try {
                reader.setInput(input);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (target == null || target.getWidth() != width || target.getHeight() != height) {
                    target = newRgb16Destination(reader, width, height, linear);
                }
                var param = reader.getDefaultReadParam();
                param.setDestination(target);
                param.setUseDestinationAsWorkspace(true);
                var frame = reader.read(0, param);
                int red = frame.getRaster().getSample(width / 2, height / 2, 0);
                System.out.printf("%s: center red = %d%n", file.getName(), red);
            } finally {
                reader.dispose();
            }
        }
    }
}

static BufferedImage newRgb16Destination(CanonCr3ImageReader reader, int width, int height,
                                         boolean linear) throws IOException {
    var space = java.awt.color.ColorSpace.getInstance(linear
            ? java.awt.color.ColorSpace.CS_LINEAR_RGB : java.awt.color.ColorSpace.CS_sRGB);
    var types = reader.getImageTypes(0);
    while (types.hasNext()) {
        var type = types.next();
        if (type.getColorModel().getColorSpace() == space && type.getSampleModel().getSampleSize(0) == 16) {
            return type.createBufferedImage(width, height);
        }
    }
    throw new IOException("The reader does not offer RGB16 in the requested encoding");
}
```

The direct path requires a complete frame at unit sampling, a zero destination offset, and the default band selection. Each channel must occupy a distinct, tightly packed unsigned-short bank at offset zero in a standalone image of the exact output size. Reader-created RGB16 images satisfy these conditions. Compatible subimages, interleaved images and requests with band selection, subsampling or partial regions follow the usual ImageIO destination-copy rules. An incompatible sample depth or explicit color encoding still raises an error.

Keep the destination and its backing arrays exclusive to a single read until `read` returns. Finish consuming each frame before the next read, or make a copy to keep it. A failed read can leave partially written sensor or RGB samples in the supplied image.

## Write a lossless CR3 using a camera profile

Select a built-in `Cr3CameraProfile` and supply a full, single-band unsigned-short Bayer
raster in native 14-bit sensor units (0–16383). The profile provides the sensor geometry,
CFA, CRX tile layout, track descriptions and preview dimensions. The writer can encode a
synthetic raster or one from `Cr3DecodeOptions.rawSensor()` and needs no sample CR3.

| Profile | Full RGGB raster including masked margins | Full JPEG |
|---|---:|---:|
| `EOS_R` | 6888 × 4546 | 6720 × 4480 |
| `POWERSHOT_G5_X_MARK_II` | 5632 × 3710 | 5472 × 3648 |
| `EOS_M50` | 6288 × 4056 | 6000 × 4000 |
| `EOS_RP` | 6384 × 4224 | 6240 × 4160 |

Choose a new destination file. To reuse an existing file, truncate it before wrapping it
in an `ImageOutputStream`.

```java
import com.photographer.focusstack.cr3.encode.Cr3CameraProfile;
import com.photographer.focusstack.cr3.imageio.CanonCr3ImageWriter;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.stream.FileImageOutputStream;
import java.awt.image.Raster;
import java.io.IOException;
import java.nio.file.Path;

static void writeCr3(Raster mosaic, Cr3CameraProfile profile, Path destination) throws IOException {
    var writer = (CanonCr3ImageWriter) ImageIO.getImageWritersByFormatName("CR3").next();
    try (var output = new FileImageOutputStream(destination.toFile())) {
        writer.setDefaultCameraProfile(profile);
        writer.setOutput(output);
        writer.write(new IIOImage(mosaic, null, null));
    } finally {
        writer.dispose();
    }
}
```

For an EOS R mosaic, pass `Cr3CameraProfile.EOS_R` as the profile. Set
`CanonCr3ImageWriteParam.setCameraProfile(profile)` on the parameters passed to
`writer.write(null, image, parameters)` to override the writer's default for one image.
An unconfigured writer reports an `IIOException`. The writer requires the full sensor grid
for the selected profile.

The writer emits the four-track lossless CRX V1 layout and generates the reduced Bayer
image and JPEGs from the mosaic. It records the selected camera model and
`Software=Photographer`. The output uses nominal black and white levels, unit white
balance gains and orientation 1. These are encoding defaults. ISO, exposure, capture
date, lens, serial number and location are omitted. [Camera profiles and defaults](../../canon-cr3-core/src/main/java/com/photographer/focusstack/cr3/encode/Cr3CameraProfile.java) · [Metadata generation](../../canon-cr3-core/src/main/java/com/photographer/focusstack/cr3/encode/Cr3ProfileMetadata.java)

All four formats have been checked with Photographer and DNGLab 0.8.0. The full Bayer
codes round-trip exactly. Preview rendering and entropy encoding use Photographer's
algorithms. Canon Digital Photo Professional compatibility remains unverified.

## Developing a preview and RGB16 strips

The following APIs are available in the development checkout. ImageIO retains its
existing RGB16 default. Choose a look explicitly on the decoder for other renderings.

```java
import com.photographer.focusstack.cr3.decode.Cr3DecodeOptions;
import com.photographer.focusstack.cr3.decode.Cr3Decoder;
import com.photographer.focusstack.cr3.processing.RawLook;
import com.photographer.focusstack.cr3.imageio.HttpRangeImageInputStream;

try (var input = new HttpRangeImageInputStream(uri, 128L << 20);
     var decoder = new Cr3Decoder()) {
    decoder.setInput(input);
    var options = Cr3DecodeOptions.cameraRendered().look(RawLook.NATURAL).exposureEv(-0.5);
    var preview = decoder.decodeCellPreview(options, 1600);
    decoder.decodeRgb16Strips(options, 256, (firstRow, strip) -> {
        // Consume this strip synchronously. Throw IOException to cancel.
    });
}
```

For local files use `decoder.setInput(path)`. The preview samples Bayer cells without
full-resolution demosaicing. For EXIF orientations 1 and 2, the single-file strip API
advances the four CRX planes of every tile together. Lossless prediction and
C-RAW wavelet synthesis keep their own state. The moving sensor window
includes demosaicing neighbours and all source rows needed by the lens map.
Release each strip after use to bound RGB memory. An invalid final subband
can be detected after earlier callbacks, so publish results only on success.

Automatic black-level normalization can depend on masked rows at the end of
the frame. In that case the reader first scans the planes covering the left
border, then opens independent cursors for development. Budget extra reads
when using range requests. The strip callback runs on the calling thread.
The decoder retains the row calibration for repeated strip reads of the
same sample and masked margin. It clears that calibration on reset or input
replacement. Changing the left margin triggers a new measurement.

With at least two workers and up to 256 rows per strip, the reader can decode
the next Bayer window while developing the current one. The callback stays
on the calling thread. For this callback API, set `maxWorkers(1)` or use
`MemoryMode.LOW_MEMORY` to keep one window. Reverse-row and transposed
callbacks (EXIF 3–8) require random access to the mosaic so they can deliver
rows in display order. Overlapping sequences also retain the mosaic.

For full RGB16 images, `AUTO` keeps the regular path when the heap estimate
fits. Full optically corrected sRGB16 reads with EXIF orientations 1–4
allocate the final image before measuring free heap. Both paths need those
banks. This lets the JVM reclaim discarded frames during allocation before
the decoder selects a worker count. Under pressure it selects the same sliding window as explicit
`MemoryMode.LOW_MEMORY`. `FAST` retains the regular path. The decoder writes
256 sensor rows at a time into the final planar banks, including transposed
columns for EXIF 5–8. With two or more available workers the predictor can
fill another window concurrently. Use `maxWorkers(1)` for a single window.
The in-place optical and tone stages run on the oriented raster. This also
works with an eligible caller-owned workspace. As with other workspace
reads, discard partial results after an error.

A full RGB16 result requires six bytes per pixel even with streaming.
Use the strip callback when the consumer can release each band immediately.
Region reads and subsampling use their own selection paths.

CAMERA uses a fitted
display transform for supported EOS R5, R7 and 1D X Mark III styles and the existing
camera curve elsewhere. NATURAL applies a gentler display curve. LINEAR bypasses the
display curve and sRGB transfer. Exposure compensation accepts −16 to +16 EV.

Use a trusted, immutable HTTP(S) URI serving identity-encoded byte ranges. The stream
requires 206 responses, caches up to 2 MiB and pins a strong ETag when present. Its
budget counts transferred payload bytes, including refetches. It refuses redirects
and whole-file responses. Full sensor development can require the entire CRX payload.

### Overlap capture imports

For a burst of local CR3 files, supply an iterable of paths in capture order.

```java
var options = Cr3DecodeOptions.cameraRendered().maxWorkers(2);
Cr3Decoder.decodeRgb16Sequence(paths, options, 256, (frame, firstRow, strip) -> {
    // Write this RGB16 window before returning. Frame numbers start at zero.
});
```

The next capture decodes while the caller develops and consumes the current one.
The worker limit applies separately to each stage. Budget space for two compact
Bayer mosaics plus the RGB16 window and optical margins. Use the single-file
strip method for lower peak memory. Black-level estimation can depend on masked
rows throughout the sensor, so each capture finishes decoding before its first
strip is developed. An IOException from the consumer stops the sequence.

## Write and read a Bayer DNG

The same `io.github.carstenartur:cr3-imageio` dependency registers a DNG writer and reader. Keep the ImageReaderSpi and ImageWriterSpi service entries when shading the JAR.

For a full-sensor CR3 import, the returned image carries the metadata needed to export the
Bayer mosaic. The following method uses the `findReader` helper from the complete example above.

```java
static void exportDng(File cr3File, File dngFile) throws IOException {
    try (var input = new FileImageInputStream(cr3File)) {
        var reader = findReader(input);
        try {
            reader.setInput(input);
            var param = reader.getDefaultReadParam();
            param.setDecodeOptions(Cr3DecodeOptions.rawSensor());
            var sensor = reader.read(0, param);
            if (!ImageIO.write(sensor, "DNG", dngFile)) {
                throw new IOException("No DNG writer for this image on the classpath");
            }
        } finally {
            reader.dispose();
        }
    }
}
```

Each sensor code occupies one unsigned 16-bit sample. A 14-bit code of 2857 is stored as 2857.
The file records its Bayer pattern, active area, orientation, black and white levels and camera
calibration. Compression is disabled. This preserves the decoded samples of both RAW and C-RAW.
Automatic CR3 calibration covers the EOS R, EOS RP, EOS M50 and PowerShot G5 X Mark II with
recognized CTMD ColorData (versions 16–19). The black level, white level and as-shot white balance
come from the capture. The two camera color matrices and their illuminants come from the
[RawTherapee 5.12 public-domain and CC0 profiles](https://github.com/RawTherapee/RawTherapee/tree/5.12/rtdata/dcpprofiles).
A missing calibration raises an `IIOException`.

For an application that already has the full native `Raster`, pass the calibration explicitly.
This example assumes the CR3 reader and `param` are configured as above.

```java
var samples = reader.readRaster(0, param);
var writer = ImageIO.getImageWritersByFormatName("DNG").next();
try (var output = ImageIO.createImageOutputStream(dngFile)) {
    writer.setOutput(output);
    var image = new javax.imageio.IIOImage(samples, null, reader.getImageMetadata(0));
    writer.write(null, image, writer.getDefaultWriteParam());
} finally {
    writer.dispose();
}
```

A different sensor source can supply `DngImageMetadata.fromDirectory(rawIfd)` with its own
geometry, Bayer pattern and calibration. A grayscale picture by itself has no CFA or camera
calibration. The writer requires a full-resolution sensor mosaic and rejects incompatible layouts.

Read the exported DNG through the standard API:

```java
var sensor = ImageIO.read(dngFile);
int code = sensor.getRaster().getSample(x, y, 0);
```

The reader supports classic TIFF DNG in either byte order, including a preview in IFD0
and a raw SubIFD. It reads unsigned 10, 12, 14 and 16-bit samples in strips or tiles,
uncompressed or in the supported single-scan SOF3 lossless JPEG layout. A Bayer CFA
returns one band and interleaved LinearRaw returns three. Read the unsigned 16-bit
raster directly for sample codes, including any linearization table. These values
are not a display rendering. BigTIFF, lossy JPEG and arbitrary DNG processing
opcodes are outside this subset.

Use `ImageIO.getImageReadersByFormatName("DNG")` to select the provider explicitly.
Generic TIFF providers may also recognize the container. Calibration round trips
apply to the original uncompressed 16-bit IFD0 Bayer layout. Extended layouts expose
basic sensor geometry. The writer emits uncompressed Bayer DNG and omits the original
CR3, JPEG preview and proprietary MakerNotes.

With an explicit DNG reader, `read(0, param)` supports a source region, subsampling and a
destination offset. If you supply a destination image, select an unsigned 16-bit band.
The reader writes the selected samples to the destination rectangle and preserves samples
outside it. DNG metadata uses the platform TIFF schema, available through
`metadata.getMetadataFormat(DngImageMetadata.NATIVE_FORMAT_NAME)`.

This product includes DNG technology under license by Adobe. [Digital Negative specification and patent license](https://helpx.adobe.com/camera-raw/desktop/dng-and-file-formats/digital-negative.html)

## Verification

Run the ImageIO checks from the Photographer checkout.

```shell
mvn -B -pl canon-cr3-imageio -am clean verify -Djava.awt.headless=true
```

For direct Java file access, command-line examples and imports in Photographer, see [CR3 import](import.md). See the [ImageIO module](../../canon-cr3-imageio/README.md), [API compatibility boundaries](../cr3-api-boundaries.md) and [CR3 manual](index.md).

### Canon CR2

The same ImageIO artifact registers a [dedicated CR2 provider](cr2.md).
For supported files, `ImageIO.read(file)` returns active-area linear RGB16.

## Matching the npm camera development

The direct Java API offers the same full-resolution camera rendering as
`decodeCR3File` from the npm package. Both return the active area in sensor
orientation with supported optics and camera contrast. Use
`decodeCameraLinear16` for the default npm encoding or `decodeCameraSrgb16`
for npm's `transfer: 'srgb'`. The latter applies the sRGB transfer to the
rounded 16-bit camera output within the same pass as tone mapping. The default ImageIO full import uses this camera rendering for eligible captures.

```java
try (var decoder = new com.photographer.focusstack.cr3.decode.Cr3Decoder()) {
    decoder.setInput(path);
    var image = decoder.decodeCameraLinear16(null, 4);
    // Consume image before using it as the next destination.
}
```

Pass a previous result as the first argument for another capture of the
same dimensions and transfer. Its green bank doubles as the Bayer plane. Each worker
retains neighbouring rows before overwriting the plane. Discard partial
output after an error. This direct import uses the full destination, with
no automatic low-memory fallback.

The calibration uses the recorded mean black and white codes, reflected
CFA edges and black subtraction after interpolation. It stores shaded
taps at float precision and interpolates them in double precision like
the Wasm workers. The [paired import test](../../scripts/benchmarks/compare_linear.py)
checks every sample on the bundled G5 X II and EOS R fixtures. Other cameras,
styles and lens profiles need separate verification.
