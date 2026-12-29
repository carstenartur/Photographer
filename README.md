# Photographer

[![CI](https://github.com/carstenartur/Photographer/actions/workflows/ci.yml/badge.svg?branch=main&event=push)](https://github.com/carstenartur/Photographer/actions/workflows/ci.yml)
[![JVM and WebAssembly parity](https://github.com/carstenartur/Photographer/actions/workflows/cr3-browser.yml/badge.svg?branch=main)](https://github.com/carstenartur/Photographer/actions/workflows/cr3-browser.yml)
[![CR3 benchmark history](https://img.shields.io/badge/CR3-benchmarks-blue)](https://carstenartur.github.io/Photographer/dev/bench/)
[![Tests](https://img.shields.io/endpoint?url=https://carstenartur.github.io/Photographer/tests/badge.json)](https://carstenartur.github.io/Photographer/tests/surefire-report.html)
[![Coverage](https://img.shields.io/endpoint?url=https://carstenartur.github.io/Photographer/coverage/badge.json)](https://carstenartur.github.io/Photographer/coverage/)
[![CPD groups](https://img.shields.io/endpoint?url=https://carstenartur.github.io/Photographer/duplication/badge.json)](https://carstenartur.github.io/Photographer/duplication/cpd.html)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)
[![SBOM](https://img.shields.io/badge/SBOM-CycloneDX-informational?logo=owasp&style=flat)](https://github.com/carstenartur/Photographer/dependency-graph/sbom)
[![Latest GitHub release](https://img.shields.io/github/v/release/carstenartur/Photographer?logo=github)](https://github.com/carstenartur/Photographer/releases/latest)
[![Maven Central](https://img.shields.io/maven-central/v/io.github.carstenartur/cr3-imageio?label=Maven%20Central)](https://central.sonatype.com/artifact/io.github.carstenartur/cr3-imageio)
[![DOI](https://zenodo.org/badge/DOI/10.5281/zenodo.24334498.svg)](https://doi.org/10.5281/zenodo.24334498)
[![RRID:SCR_029476](https://img.shields.io/badge/RRID-SCR_029476-blue)](https://scicrunch.org/resolver/SCR_029476)

Photographer controls Canon cameras over Wi-Fi (CCAPI) and USB (PTP). Capture a focus sweep, align the frames and merge sharp detail from several distances. You can try the workflow with a mock camera or develop existing RAW files locally.

**[Start with a mock camera](docs/quickstart.md)** · **[Explore the RAW gallery](https://carstenartur.github.io/Photographer/cr3/gallery.html)** · **[Open a local file](https://carstenartur.github.io/Photographer/cr3/)** · [Latest release](https://github.com/carstenartur/Photographer/releases/latest)

![Mock camera profile showing the generated live view, battery level and camera settings](docs/screenshots/mock-camera.webp)

## Capture and combine photographs

Follow the [Docker Compose quickstart](docs/quickstart.md) to set an administrator password and open the application on port 8080. Select a camera, capture a focus stack, then open **Gallery → Merge Stack**. Drag the divider to compare the result with a source frame.

| Goal | Guide |
| --- | --- |
| Connect a camera or import originals | [Camera setup](docs/camera-setup.md) · [Backup and import](docs/original-import.md) |
| Merge a stack or inspect depth | [Choose a fusion method](docs/web-interface.md#merge-a-focus-stack) · [Refocus a series](docs/web-interface.md#depth-and-refocusing) |
| Photograph a face | [Calibrate a short sequence](docs/calibrated-portrait.md) · [Hyperreal Portrait](docs/hyperreal-portrait.md) · [Portrait stacking](docs/portrait-focus-stack.md) |
| Trigger the shutter when a bird appears | [Local bird detection](docs/web-interface.md#photograph-birds-at-a-fixed-location) · [Model setup](docs/developer/operations.md#local-bird-observer) |
| Automate capture | [Recipes](docs/capture-recipes.md) · [Python camera agent](docs/capture-recipes.md#external-camera-agent) · [REST API](docs/api.md) |
| Plan measurements or test an algorithm | [Focus coverage and astronomical dithers](docs/measurement-plans.md) · [Fresnel](docs/fresnel-capture.md) · [Public focus sequences](docs/focus-public-scenes.md) |

Hardware tests cover CCAPI live view, focus drive and capture on the PowerShot G5 X Mark II, plus USB/PTP CR3 capture on that camera and the EOS R. [Check workflow support](docs/local-camera-independence.md) before relying on a particular body or firmware.

## Work with RAW files

The standalone libraries work independently of the camera application. Compare the embedded JPEG with a RAW development in the [gallery](https://carstenartur.github.io/Photographer/cr3/gallery.html?lang=en#4696), or open your own file in the browser without uploading it.

[![Photographer gallery showing the EOS R5 still life, the camera JPEG and the measured CR3 data transfer](docs/screenshots/cr3-gallery.webp)](https://carstenartur.github.io/Photographer/cr3/gallery.html?lang=en#4696)

### Swift

The [native Swift package](swift/README.md) develops selected Canon CR2, CR3, C-RAW and DNG files, streams RGB16 rows to TIFF, and provides focus stacking, relative depth, refocusing and exposure fusion. Open the repository root in Xcode or run `swift test` with Swift 5.9 or later. [CR3 coverage](swift/Reference/CR3.md) · [CR2 and DNG coverage](swift/Reference/TIFF.md)

### Browser and npm

[Embed a photograph or process RGB16 strips](cr3-browser/README.md) with [@carstenhammer/cr3-decoder](https://www.npmjs.com/package/@carstenhammer/cr3-decoder). The viewer runs on a static website with the worker and WebAssembly assets served alongside it. It supports selected Canon CR3, CR2 and DNG files.

[Full sRGB16 import results](docs/cr3/srgb16-results.md) compare Java, ImageIO and Node with LibRaw. They include both memory targets and missed timings on a second machine. The [JMH procedure](docs/cr3-benchmarking.md) also measures the headless Fiji composite.

### Java, Fiji and the command line

For Java applications, the standalone [ImageIO libraries](docs/cr3/imageio.md) read [selected CR2 files](docs/cr3/cr2.md) and supported Canon CR3 RAW and C-RAW files as RGB16, import Bayer and LinearRaw DNG, and write lossless CR3 and uncompressed Bayer DNG.

With the [ImageIO dependency](docs/cr3/imageio.md#run-the-minimal-example) on the classpath, `ImageIO.read(file)` develops supported Canon RAW files into three unsigned 16-bit channels. The standalone CR3 libraries and the [RAW Importer (CR2/CR3)](cr3-imagej/README.md) plugin for Fiji and ImageJ require Java 21 or newer. The plugin opens supported Canon CR2 and CR3 files as sensor mosaics or three-channel 16-bit images.

[Supported formats and APIs](docs/cr3/index.md) · [Install in Fiji](docs/cr3/fiji-update-site.md) · [CLI examples](docs/cr3/cli.md) · [Camera rendering and benchmarks](docs/cr3/camera-rendering.md#import-cost) · [JPEG comparisons](docs/cr3/camera-jpeg-comparison.md)

## Build and test

Run the product checks used by CI from the repository root. They require JDK 25, Maven 3.9+, Python 3 and a Docker daemon for the Testcontainers integration tests.

```bash
bash scripts/verify-product.sh
```

For the browser and its Java dependencies, run `mvn -Pbrowser -pl cr3-browser -am clean verify`. The [testing guide](docs/developer/testing.md) covers faster local checks. See the [benchmark history](https://carstenartur.github.io/Photographer/dev/bench/) for performance trends.

[Developer manual](docs/developer/index.md) · [Module map](docs/developer/modules.md) · [Plugins](plugin-api/README.md) · [Vision providers](ai-vision/README.md) · [Contributing](CONTRIBUTING.md) · [Report a vulnerability privately](SECURITY.md)

AI tools assist with code, tests and documentation. The maintainer directs the project and makes release decisions. The [clean-room engineering record](docs/cleanroom/README.md) documents the CR3 and CRX implementation and its validation.

## Citation and license

Cite **Photographer, RRID:SCR_029476** and the DOI of the release you used. [Citation metadata](CITATION.cff) · [Project DOI](https://doi.org/10.5281/zenodo.24334498) · [Carsten Hammer](https://orcid.org/0009-0005-1047-6381) · [Regelsuche measurement planning](docs/measurement-plans.md#reproducing-a-measurement-plan)

Photographer’s code is available under the [MIT License](LICENSE). The three lens calibration tables distributed with `cr3-processing` use CC BY-SA 3.0. [Lensfun data, attribution and license](canon-cr3-processing/src/main/resources/META-INF/lensfun/NOTICE.txt)
