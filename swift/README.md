# Photographer for Swift

The Swift package develops supported RAW originals and combines image series locally.
The library has no Java, network or third-party runtime dependency. Its manifest
is at the [repository root](../Package.swift). Use a local checkout in Xcode
or a tested Git revision while this package is under review.

## Develop a camera original

Use Swift 5.9 or later and target iOS 17, macOS 14 or a Linux Swift toolchain.
For a sibling checkout, add `.package(path: "../Photographer")` to your
manifest and `.product(name: "Photographer", package: "Photographer")` to
the consuming target. SwiftPM builds the Swift library and its small C SIMD
target. A remote checkout also fetches the camera fixtures and Java sources.

```swift
import Foundation
import Photographer

func inspect(_ source: URL, saveTo destination: URL) throws -> FrameStatistics {
    let original = try Data(contentsOf: source, options: .mappedIfSafe)
    let preview = try RawDecoder.develop(original, options: Development(maxDimension: 1024))
    try RGB16TIFF.develop(original, to: destination)
    return FrameStatistics(preview)
}
```

Use a new local destination. The uncompressed TIFF has three unsigned
16-bit channels. It omits EXIF and ICC data. To retain the original sensor
codes, use `RawDecoder.decode` or the per-row `CR3Decoder.decodeRows`.
The original is never rewritten. DNG writing requires the caller's
calibrated XYZ-to-camera matrix.

The renderer ports the three-row, bilinear Java `Rgb16Developer` path.
It applies available levels and gains, interpolates from the stored raster
including crop neighbours, then applies the optional matrix and transfer
function. Choose `.linear` for linear data. The default uses the sRGB transfer
curve with camera primaries. Specify `matrix: .canonCompact` for the
approximate G5 X Mark II / G7 X Mark III D65 transform or `.canonEOSR` for
EOS R, R5, R6 and R8. These matrices come from `CameraColorMatrixRegistry`.
The output lacks the full Java camera look, orientation, automatic lens
corrections and DNG color profile processing.

A size limit samples the developed grid at a fixed integer interval. It
bounds output, with possible aliasing on fine detail. CR3 reads sensor rows
directly into the development window. CR2 and DNG allocate one sensor
raster. Keep the input alive during synchronous processing, check errors
and discard partial rows on failure. Run processing outside the UI thread.

## Select CPU and GPU processing

`CR3Decoder.decode(_:)` uses up to four independent plane readers. Pass
`maxWorkers: 1` for serial decoding. Row streaming and `Development` default
to one reader. A larger limit permits up to 64 prefetched sensor rows.
Callbacks stay ordered and synchronous. The C target uses NEON on ARM64,
SSE2 on supported x86 targets and scalar code elsewhere.

On a Metal device you can reuse one processor across a series.

```swift
func acceleratedStack(_ inputs: [Data]) throws -> FocusResult {
    let gpu = try MetalProcessor()
    let options = Development(maxDimension: 1024, maxWorkers: 4, metal: gpu)
    var stack = FocusStack(smooth: true, metal: gpu)
    for input in inputs {
        try stack.add(RawDecoder.develop(input, options: options))
    }
    return try stack.result()
}
```

Metal processes bounded strips for demosaicing, color conversion, multiscale
detail and focus selection. Decoding the sensor, registration and smoothing
stay on the CPU. GPU math uses single precision, so colors and near-tied
focus decisions may differ. The GPU path supports at most 65,536 pixels per
axis. On failure discard any partial output and restart the series without
the processor. The default CPU path needs no Metal device.

The [Linux comparison with Java](Reference/cr3-results-linux.md) covers
native sensor decoding. See the [benchmark protocol](Reference/benchmark-cr3.md)
to reproduce it. GPU throughput and latency require measurements on a device.

## Combine a series

```swift
func stack(_ files: [URL]) throws -> FocusResult {
    var stack = FocusStack(smooth: true)
    for file in files {
        let data = try Data(contentsOf: file, options: .mappedIfSafe)
        try stack.add(RawDecoder.develop(data, options: .init(maxDimension: 1024)))
    }
    return try stack.result()
}
```

Use the sharp composite directly or call `refocused(plane: 1)` to select
the first capture. Depth values index the input sequence. Physical
distance requires independent calibration.

| API | Scope and assumptions |
| --- | --- |
| `FocusAnalysis`, `FrameStatistics` | Laplacian energy, tile scores, brightness, and clipping in the supplied raster. A low score may reflect low texture. |
| `FocusRegistration`, `FocusStack` | Global translation and scale, multiscale detail, confidence and optional edge-aware smoothing. Two to 48 frames, up to 32 million pixels each by default. Local motion can leave artifacts. |
| `CaptureAdvisor` | Accumulate coverage across registered frames and suggest a focus or exposure change. Thresholds depend on resolution and scene. Brightness checks are global and heuristic. No camera commands or minimum-cover search. |
| `HDRFusion` | Combine aligned, stationary sRGB-encoded exposures with known EV offsets using the portrait exposure response. Fuse one group per focus plane before stacking. No motion compensation. |
| `PortraitPlanner` | Measure nine areas using five supplied face landmarks, then select and optionally validate calibrated focus and exposure positions. |
| `AstroStack` | Detect stars and estimate shifts. Combine linear RGB16 frames using mean, median or sigma clipping. Registration omits rotation and field distortion. |
| `BirdTriggerPolicy` | Decide when another shot is due from timestamped presence observations. A detector supplies the observations. No model is included. |
| `ProcessingRouter` | Choose one compatible execution closure using measured compute, memory, queue and transfer estimates. Remote execution requires per-job permission. Applications supply the transport. |
| `MetalSharpness` | Optional Apple GPU implementation of live-view sharpness. Reuse an instance off the UI thread. CPU analysis is the portable path. |

## Verify a checkout

```sh
swift test -Xswiftc -warnings-as-errors
swift test -c release -Xswiftc -warnings-as-errors
bash swift/Reference/check-development.sh
bash swift/Reference/check-focus.sh
bash swift/Reference/benchmark-cr2.sh /path/to/799.cr2
```

The JVM reference checks use a JDK (tested with Java 25). Development
also needs the SLF4J API jar, configurable via `SLF4J_API`. The two
scripts regenerate the test values from the original Java algorithms.
RGB samples are checked as integers. Relative depth and confidence
are compared after rounding to one thousandth. The CR2 timing script
warms both runtimes twice, checks all seven sensor fingerprints per
runtime, and reports the median of five measured decodes. It excludes
file loading, color development and the checksum.

[CR3 sensor checks](Reference/CR3.md) and [CR2 and DNG sensor checks](Reference/TIFF.md)
list coverage, limitations and the optional external originals. Release tests
read the 13 repository photographs and can include two more C-RAW, four
CR2 and one DNG input. Debug tests use small fixtures and selected rows.
Metal tests require the Apple SDK and a Metal device. Tests do not contact
a camera or download samples.

The port follows Photographer's own Java implementations and the
[clean-room record](../docs/cleanroom/README.md). Code is covered by the
[repository MIT license](../LICENSE). The Swift target includes no Lensfun
tables or third-party model weights.
