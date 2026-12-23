# Hand off a developed CR3 to three TIFF readers

[VerifyRgb16.java](VerifyRgb16.java) opens a CR3 with Photographer via
`ImageIO.read(File)`, writes a temporary RGB16 TIFF with the JDK and checks
every channel value after three independent reads. Use the individual
methods as examples. The TIFF carries developed pixels. It does not preserve
the Bayer mosaic, Canon metadata or editing history. None of the three
consumers needs a native CR3 reader.

* **TwelveMonkeys** selects its TIFF reader explicitly. With 3.12.0, using
  the first available TIFF writer can fail for unsigned shorts, so the
  example selects the writer from the JDK's java.desktop module.
* **SCIFIO** uses TiffParser and checks its planar output in file byte order.
* **Bio-Formats** uses TiffReader and handles both planar and interleaved data.

## Run outside the Fiji GUI

Use JDK 21 or later and Fiji with SCIFIO and Bio-Formats. Extract
`cr3-fiji-install.zip` from [Photographer 0.1.13](https://github.com/carstenartur/Photographer/releases/tag/v0.1.13)
into Fiji following the [installation instructions](../../docs/cr3/fiji-update-site.md).
Keep TwelveMonkeys in a separate directory. From this example directory on
Linux or macOS, set FIJI to the directory containing jars and plugins.

```sh
set -eu
: "${FIJI:?Set FIJI to the Fiji application directory}"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
for artifact in imageio-tiff imageio-core imageio-metadata common-lang common-io common-image; do
  group=${artifact%%-*}
  curl -fsSL "https://repo.maven.apache.org/maven2/com/twelvemonkeys/$group/$artifact/3.12.0/$artifact-3.12.0.jar" -o "$work/$artifact.jar"
done
cp="$work:$work/*:$FIJI/jars/*:$FIJI/jars/bio-formats/*:$FIJI/plugins/CR3_Sensor_Import.jar"
javac -proc:none -cp "$cp" -d "$work" VerifyRgb16.java
java -Djava.awt.headless=true -Xmx1g -cp "$cp" VerifyRgb16 /path/to/sample.cr3
```

The check ran against Photographer's sample.cr3 on Java 21 with
TwelveMonkeys 3.12.0, SCIFIO 0.49.2 and Bio-Formats 9.0.0.
Expected output is `All three readers matched 5496 x 3668 RGB16`.
Allow about 122 MB of temporary disk space for this image. This is a
correctness check with extra copies and disk I/O, outside the
[import benchmarks](../../docs/cr3/srgb16-results.md).
