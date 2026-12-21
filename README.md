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
[![npm alpha](https://img.shields.io/npm/v/@carstenhammer/cr3-decoder/alpha?logo=npm)](https://www.npmjs.com/package/@carstenhammer/cr3-decoder)
[![Maven Central](https://img.shields.io/maven-central/v/io.github.carstenartur/cr3-imageio?label=Maven%20Central)](https://central.sonatype.com/artifact/io.github.carstenartur/cr3-imageio)
[![DOI](https://zenodo.org/badge/DOI/10.5281/zenodo.24334498.svg)](https://doi.org/10.5281/zenodo.24334498)
[![RRID:SCR_029476](https://img.shields.io/badge/RRID-SCR_029476-blue)](https://scicrunch.org/resolver/SCR_029476)

Control a compatible Canon camera over Wi-Fi (CCAPI) or USB (PTP), capture a focus sweep and merge it in the browser. You can also try the mock camera or process existing photographs without connecting a camera.

[Try the RAW gallery](https://carstenartur.github.io/Photographer/cr3/gallery.html) or [open your own RAW file](https://carstenartur.github.io/Photographer/cr3/) without uploading it. The [browser decoder](#display-canon-cr3-files-in-the-browser) also works on static websites.

For Java applications, the standalone [ImageIO libraries](docs/cr3/imageio.md) read [selected CR2 files](docs/cr3/cr2.md) and supported Canon CR3 RAW and C-RAW files as RGB16, import Bayer and LinearRaw DNG, and write lossless CR3 and uncompressed Bayer DNG.

| What would you like to do? | Start here |
|---|---|
| Control a camera or try a focus stack without hardware | [Start the web application](docs/quickstart.md) · [Illustrated walkthrough](docs/web-interface.md) |
| Merge a focus stack and inspect the result | [Choose a fusion method](#focus-fusion) · [Gallery walkthrough](docs/web-interface.md#merge-a-focus-stack) |
| Plan a short focus and exposure series from test photographs | [Calibrated portrait capture](docs/calibrated-portrait.md) |
| Keep one expression or combine focus across a face | [Hyperreal Portrait](docs/hyperreal-portrait.md) · [Portrait focus stacking](docs/portrait-focus-stack.md) |
| Estimate relative depth, refocus or reduce noise | [Series and confidence maps](docs/web-interface.md#depth-and-refocusing) · [Fixed-focus bursts](docs/web-interface.md#reduce-burst-noise) |
| Check focus coverage or plan astronomical dithers | [Measurement planning API](docs/measurement-plans.md) · [Test a stop recommendation](docs/focus-pilot.md) |
| Photograph a bird arriving at a feeder or perch | [Set up local bird detection](docs/web-interface.md#photograph-birds-at-a-fixed-location) · [Filter by local species examples](docs/web-interface.md#local-species-examples) |
| Pair Fresnel and capture a measurement with a mock camera | [Pairing, capture and recovery](docs/fresnel-capture.md) |
| Read CR3 or write lossless CR3 and Bayer DNG in Java | [ImageIO dependency and working examples](docs/cr3/imageio.md) · [Camera compatibility](docs/cr3/camera-coverage.md) |
| Display CR3 on a website or read a local file | [Install the npm package and embed a photo](#display-canon-cr3-files-in-the-browser) · [Browser API](cr3-browser/README.md) |
| Understand the CR3 container and CRX bitstream | [CR3 and CRX format reference](docs/cr3/format.md) · [CR3 / CRX manual](docs/cr3/index.md) |
| Open a Bayer mosaic or a color image in Fiji | [Install the Fiji update site](docs/cr3/fiji-update-site.md) · [Import sensor data](cr3-imagej/README.md) · [Open a color image](docs/cr3/fiji-update-site.md#open-a-color-image) |
| Inspect a CR3 or export a preview from the command line | [CLI commands](docs/cr3/cli.md) |
| Review the CR3 reader and writer provenance | [Reviewer guide](docs/cleanroom/reviewer-guide.md) |
| Find the stable release and check its downloads | [0.1.11 upgrade notes](docs/releases/0.1.11.md) · [Latest release and downloads](https://github.com/carstenartur/Photographer/releases/latest) |
| Build or extend Photographer | [Developer manual](docs/developer/index.md) · [Project verification](docs/developer/testing.md) |

![Mock camera profile showing the generated live view, battery level and camera settings](docs/screenshots/mock-camera.webp)

The application builds with JDK 25 and Maven 3.9+. The standalone CR3 libraries and Fiji importer run on Java 21 or newer.

## Features

**Capture**
- Live view, focus stepping and remote shutter release via Canon’s Camera Control API (CCAPI)
- Mock camera backend for development and testing without hardware
- PTP/USB camera backend (`camera-ptp`)

**Imaging & AI**
- Adaptive focus-stacking capture with CR3 media ingestion
- CR3 inspection and native Java decoding of 14-bit Canon V1 lossless RAW and three-level C-RAW ([supported cameras and measurements](docs/cr3/decoder.md))
- Astro capture, star registration and stacking
- Local bird detection in camera live view, with a selectable observation region and automatic photo capture
- Wildlife observer with pluggable AI vision providers (local YOLOX-Nano, Gemini, mock)
- Experimental timed capture and face-orbit session prototypes

**Plugins**
- Runtime plugin loading via Java `ServiceLoader` — no framework required
- Plugin interfaces: `AnalysisPlugin`, `CameraBackendPlugin`, `VisionProviderPlugin`
- Drop JAR into the plugins directory; the application discovers it automatically

**Operations**
- PostgreSQL persistence (H2 in-memory for local/test)
- Hibernate Search / Lucene full-text search
- REST API with OpenAPI documentation
- Docker-first deployment with `docker compose`

## Focus fusion

For line targets, the [coverage API](docs/measurement-plans.md#focus-coverage) can check the requested line direction before suggesting a stop. A sharp background can still mislead the measurement. Select the subject area and inspect the result.

The [Series page](docs/web-interface.md#depth-and-refocusing) estimates relative depth and renders a selected focus plane as RGB16, using multiscale focus evidence and the existing conservative registration. See the [depth/refocus comparison and memory requirements](docs/focus-depth-refocus.md). For fixed-focus bursts use [RGB16 noise reduction](docs/web-interface.md#reduce-burst-noise).

Open **Gallery**, choose a **Focus fusion** method and select **Merge Stack** on a completed job. Drag the divider to compare the first capture with the merged image before downloading the PNG.

- **Pixel** (default) takes each pixel from the frame with the strongest local detail.
- **Regional** blends frames using nearby edges to reduce grain when the images already line up.
- **Adaptive** (experimental) corrects small shifts and changes in magnification on stationary subjects. If only parts of the scene match, it can align those areas individually.
- **[Adaptive · suppress double edges](docs/web-interface.md#suppress-doubled-edges-in-the-gallery)** checks split edges and narrow bright echoes against source frames. Compare both Adaptive outputs at full size on lettering and fine patterns.

See the [illustrated comparison](docs/web-interface.md#merge-a-focus-stack), [REST API](docs/api.md#analysis), [alignment and weighting algorithm](docs/cr3-benchmarking.md#adaptive-fusion-and-registration) and [results for 65 and 999 Canon RAWs](docs/focus-benchmark.md#adaptive-fusion-on-the-canon-sweep). [Replay ten public focus sequences](docs/focus-public-scenes.md) to compare shorter selections in all three modes without a camera.

## Architecture

```mermaid
flowchart TD
    UI["Web interface"] -->|HTTP| APP["Spring Boot application"]
    APP --> CAM["Camera backends"]
    APP --> DB["Storage"]
    APP --> IO["CR3 and DNG ImageIO"]
    FIJI["Fiji CR3 importers"] --> IO
    IO --> CORE["CR3 decoder"]
    CLI["CR3 command line"] --> CORE
```

The packaged application serves the React frontend and runs capture jobs. The same decoder is available independently through ImageIO, Fiji and the CLI. [Architecture and module dependencies](docs/developer/architecture.md)

## Modules

Find the Maven modules, dependency layers and supported library interfaces in the [Developer Manual](docs/developer/modules.md). The [CR3 module map](docs/cr3/index.md#module-map) identifies the standalone library artifacts.

Build Java and the browser package together with `mvn -Pbrowser -pl cr3-browser -am clean verify`.
See [shared versioning, parity checks and benchmarks](cr3-browser/README.md#build-and-verification-in-the-photographer-checkout).

## Display Canon CR3 files in the browser

[Try the gallery](https://carstenartur.github.io/Photographer/cr3/gallery.html) · [Open a local file](https://carstenartur.github.io/Photographer/cr3/) · [npm package](https://www.npmjs.com/package/@carstenhammer/cr3-decoder) · [Browser API](cr3-browser/README.md)

[![Photographer gallery showing the EOS R5 still life, the camera JPEG and the measured CR3 data transfer](docs/screenshots/cr3-gallery.webp)](https://carstenartur.github.io/Photographer/cr3/gallery.html?lang=en#4696)

Compare the embedded JPEG with a RAW preview developed in your browser. Try Camera Look for Canon CR3, or choose Natural or Linear RGB16 for CR3 and DNG. The [Pixel 3a DNG](https://carstenartur.github.io/Photographer/cr3/gallery.html?lang=en#3496) displays its JPEG after 134,379 of 12,413,696 bytes. The gallery copy omits GPS metadata.

The [EOS R5 still life](https://carstenartur.github.io/Photographer/cr3/gallery.html?lang=en#4696) displays the embedded JPEG after reading 355,810 bytes of the 6,975,574-byte original. The viewer fetches the remaining bytes only when you request RAW. For full resolution, it processes RGB16 in strips of up to 64 rows.

### Embed a photograph

```sh
npm install @carstenhammer/cr3-decoder@alpha
```

Serve the installed package directory at `/cr3/`, including the worker and `dist/` assets. Place your original on a server that supports HTTP byte ranges.

```html
<script type="module" src="/cr3/viewer.js"></script>
<cr3-image src="/photos/lake.cr3" width="800" loading="lazy"
           alt="Autumn trees by the lake" controls></cr3-image>
```

The [local viewer](https://carstenartur.github.io/Photographer/cr3/) reads files on your device. When hosting a gallery, anyone who can access a CR3 URL can download the complete original and its metadata. The four gallery photos are [CC0 samples from raw.pixls.us](https://carstenartur.github.io/Photographer/cr3/photos/SOURCES.txt).

## Import Canon CR3 files in Java

Since 0.1.9, `ImageIO.read(file)` develops a full-resolution sRGB image with three unsigned 16-bit channels. Use `image.getRaster().getSample(x, y, band)` to access the full precision. Version 0.1.8 defaults to RGB8 and offers RGB16 through reader parameters. The standalone `cr3-core` decoder also accepts a file path directly.

[Run the minimal Maven example](docs/cr3/imageio.md#run-the-minimal-example) · [ImageIO setup and parameters](docs/cr3/imageio.md) · [Write lossless CR3](docs/cr3/imageio.md#write-a-lossless-cr3-using-a-camera-profile) · [Export a Bayer DNG](docs/cr3/imageio.md#write-and-read-a-bayer-dng) · [Maven release status](docs/cr3-maven-central.md)

### Camera-like RGB16 development

The current development version includes the available lens and camera tone profiles in normal RAW development, including `ImageIO.read(file)` and the ImageJ color importer. Profiles cover the **PowerShot G5 X Mark II** and **EOS R** combinations listed in the guide. Each stage can be disabled through the read parameters; `cameraRendered()` remains an explicit RGB16 factory for the same rendering. The table compares the earlier neutral rendering with the profiled default against the embedded camera JPEG across 48 image regions. Smaller median ΔE00 indicates a closer match on that exposure.

| Original | Neutral RGB16 | Profiled RGB16 default |
| --- | ---: | ---: |
| G5 X Mark II, dim interior | 10.04 | 4.96 |
| EOS R, RF 85 mm F2 Macro, plant | 21.26 | 6.44 |
| EOS R, RF 24–105 mm F4 L at ISO 12800 | 2.41 | 2.86 |
| EOS R, RF 50 mm F1.2 L, portrait (tone only) | 15.42 | 6.69 |

The high-ISO example reaches 1.99 with lens shading set to zero and the other corrections active. [Supported lenses, settings, import cost and results for all eleven originals](docs/cr3/camera-rendering.md)

### RGB16 import performance

On three captures with lens profiles, full RGB16 imports took **3–15% less time** with [PR #510](https://github.com/carstenartur/Photographer/pull/510) than with [PR #507](https://github.com/carstenartur/Photographer/pull/507). Both RAWs improved in all three rounds. The C-RAW result varied by round. Peak memory stayed close to the previous Java reader. Java used more aggregate CPU time than LibRaw on these three inputs. The [complete comparison](docs/cr3-results/2026-12-15-balanced-import/README.md) includes CPU time, native Bayer reads, individual timings and a second run in reverse order.

| Original | PR #507, ms | PR #510, ms | LibRaw 0.22.3, ms | PR #510 peak RSS, MiB | LibRaw peak RSS, MiB |
|---|---:|---:|---:|---:|---:|
| G5 X II RAW | 569.1 | 481.8 | 690.0 | 235.6 | 317.2 |
| G5 X II C-RAW | 585.4 | 566.4 | 747.0 | 230.2 | 317.0 |
| EOS R RAW | 1044.1 | 924.3 | 1211.8 | 307.2 | 469.1 |
| R5 II C-RAW | 257.8 | 216.3 | 599.9 | 202.4 | 279.6 |

These are warm `ImageIO.read(File)` imports with Java 25 and the Vector API on four AMD EPYC logical CPUs. Crops and colour processing differ. The R5 II lens had no matching profile. Native Bayer data agreed byte for byte with LibRaw on 13 originals.

The [windowed reader study](docs/cr3-results/2026-12-15-windowed-import/README.md) measured a 49–62% time reduction when reading every fourth row and column on two RAWs, and 81–88% for a 512 × 512 region. It also covers restricted heaps and 65-frame merges. The [earlier profiled comparison](docs/cr3-results/2026-12-15-profiled-import/README.md) covers PR #504.

[Camera rendering](docs/cr3/camera-rendering.md#import-cost) · [Comparison with Canon JPEGs](docs/cr3/camera-jpeg-comparison.md) · [Earlier neutral RGB16 comparison](docs/cr3/import-comparison-2026-11-24/README.md)

## Run the web application

Follow the [quickstart](docs/quickstart.md) to build with Docker Compose, set the administrator password and run a capture job with a mock camera. It also covers running the packaged JAR with an in-memory database. For a physical camera, create a profile for its transport and check the operations its firmware advertises. [Camera setup](docs/camera-setup.md)

## Build and test

Run the product checks used by CI from the repository root. They require JDK 25, Maven 3.9+, Python 3 and a Docker daemon for the Testcontainers integration tests.

```bash
bash scripts/verify-product.sh
```

Pass `-DskipITs=true` for faster feedback. The [testing guide](docs/developer/testing.md) covers frontend, module-specific and hardware checks.

## Configuration

The [Compose environment template](.env.example) lists the settings needed for local startup. The [quickstart](docs/quickstart.md) explains how to configure them. See the [operations guide](docs/developer/operations.md) for application profiles, credentials and persistent data.

## External camera agent

Run Photographer on the host connected to the camera. The Python 3.9+ client uses
the existing capture recipe API. It does not install software on the camera or
change its firmware. Save this example as `sweep.json`:

```json
{"operation":"focus-stack","frames":3,"focusStep":-2,"settleTimeMs":50}
```

```bash
python3 scripts/camera_agent.py simulate sweep.json
```

The offline preview shows the earliest shutter times, excluding lens movement,
exposure and transfer time. The host moves focus **before every frame**, including
the first. Use -3 to -1 for near or 1 to 3 for far, 2–1000 frames and 0–10000 ms
settling time. Steps are relative, not physical distances. Set exposure on the
camera; the agent does not restore focus or accept exposure overrides.

`capabilities` queries the selected profile without moving focus or releasing
the shutter. `focus: true` indicates relative focus control through Photographer,
not support for running code on the camera. **`start` triggers real captures**
and checks for this capability before saving a recipe.
Replace the example origin, username and camera profile ID. The client prompts
for the password; HTTP is allowed only on `127.0.0.1` or `[::1]`.

```bash
server=https://photographer.example
python3 scripts/camera_agent.py capabilities --server "$server" --user alice --camera cam
python3 scripts/camera_agent.py start sweep.json --server "$server" --user alice --camera cam
python3 scripts/camera_agent.py status RUN_UUID --server "$server" --user alice
python3 scripts/camera_agent.py cancel RUN_UUID --server "$server" --user alice
```

Use the returned run `id` for `RUN_UUID`, not the saved recipe ID. Each start
saves a recipe and submits one asynchronous run. The host must stay running
and connected to the camera, but the client can disconnect. Check run history
before retrying a lost response to avoid duplicate captures. Cancellation is
cooperative; check status again to confirm.

## Plugins

The `plugin-api` module defines three extension points discovered at runtime via `java.util.ServiceLoader`:

- **`AnalysisPlugin`** — custom image analysis steps inserted into capture workflows.
- **`CameraBackendPlugin`** — additional camera backends (supplement the built-in CCAPI and PTP backends).
- **`VisionProviderPlugin`** — additional AI vision providers for the Observer workflow.

To add a plugin, implement the interface, register the implementation in `META-INF/services/`, and drop the JAR into the directory configured by `FOCUSSTACK_PLUGINS_DIR`. The application discovers it on the next startup without recompilation.

See [`plugin-api/`](plugin-api/) for the interface source.

## AI Vision

The `ai-vision` module provides a `VisionProvider` interface that decouples the Observer workflow from specific AI provider APIs. Implementations ship with the project:

- **`MockVisionProvider`** — returns pre-configured results; suitable for development and CI.
- **`GeminiVisionProvider`** — calls the Google Gemini API; requires `GEMINI_API_KEY`.
- **`LocalBirdVisionProvider`** — runs a [separately configured YOLOX-Nano model](docs/developer/operations.md#local-bird-observer) on the application host. The **Observer → Live bird detection** panel uses it to detect generic birds before capture, without a cloud account or API key. An optional [example-based species filter](docs/web-interface.md#local-species-examples) runs on detected crops. See [settings and operating limits](docs/developer/operations.md#local-bird-observer).

Configure `OBSERVER_AI_PROVIDER=gemini` and `GEMINI_API_KEY` for the existing Observer classification pipeline. Pass these variables into the application container when using Compose. The local live trigger uses `LocalBirdVisionProvider` and records its bird result directly; it does not invoke Gemini after capture.

See [`ai-vision/README.md`](ai-vision/README.md) for full configuration details and the [model notice](ai-vision/src/main/resources/com/photographer/focusstack/ai/local/MODEL-NOTICE.md) for provenance and the outstanding upstream clarification about pretrained weights.

## Hardware-backed camera evidence

- **Canon PowerShot G5 X Mark II:** CCAPI live view, capture, focus drive and manual focus-stacking flow; USB/PTP CR3 fixture capture.
- **Canon EOS R:** USB/PTP CR3 capture with committed ISO variants and external reference outputs.

Other compatible Canon cameras may work but are not officially verified. See [docs/camera-setup.md](docs/camera-setup.md) and the model/firmware evidence issues for the exact support boundary.

## Reports & Benchmarks

The scheduled Maven site publishes the test, coverage and duplicate-code reports. The CPD badge counts duplicate groups in production Java code across modules, using a minimum of 100 matching tokens. [Scope and local reproduction](docs/developer/testing.md#duplicate-code-report-cpd). CR3 benchmark runs update the performance history for relevant changes on `main`.

- [Test Report](https://carstenartur.github.io/Photographer/tests/surefire-report.html)
- [Coverage Report](https://carstenartur.github.io/Photographer/coverage/)
- [Duplicate Code Report (CPD)](https://carstenartur.github.io/Photographer/duplication/cpd.html)
- [JMH Benchmark History](https://carstenartur.github.io/Photographer/dev/bench/)

## Documentation

- [Developer Manual](docs/developer/index.md) — architecture, modules, testing, contributing and documentation authority
- [Publish a release](docs/developer/ci.md#publish-a-release)
- [Contributing](CONTRIBUTING.md)
- [Security Policy](SECURITY.md)
- [Public Release Checklist](docs/public-release.md)
- [Quickstart and first capture](docs/quickstart.md) · [Web interface walkthrough](docs/web-interface.md)
- [REST API Reference](docs/api.md)
- [Camera Setup](docs/camera-setup.md)
- [CR3 / CRX clean-room engineering record](docs/cleanroom/README.md)

## Contributing

Contributions are welcome. Start with [CONTRIBUTING.md](CONTRIBUTING.md) and the canonical [developer contribution guide](docs/developer/contributing.md). There is no formal CLA; by submitting a pull request you agree to license your contribution under the MIT License.

Photographer uses a clean-room implementation of CR3 and CRX. The engineering record documents the technical references and tests. [CR3/CRX engineering record](docs/cleanroom/README.md)

Security vulnerabilities must be reported privately according to [SECURITY.md](SECURITY.md).

## AI-assisted development

AI tools are used during development, including for code, documentation and tests. Project direction and release decisions remain with the maintainer. The [CR3/CRX engineering record](docs/cleanroom/README.md) documents the technical references, experiments and validation evidence behind the implementation.

## Citation and authorship

### Mathematical measurement planning

Photographer uses [Regelsuche (RRID:SCR_029478)](https://scicrunch.org/resolver/SCR_029478) for minimum-cover focus selection, calibrated portrait capture planning and effective-resistance analysis of registered astronomical frames. See [measurement plans](docs/measurement-plans.md), [calibrated portrait](docs/calibrated-portrait.md) and [focus benchmark](docs/focus-benchmark.md). Cite the exact SDK artifact used; the resource RRID and [concept DOI](https://doi.org/10.5281/zenodo.20951899) do not identify a particular SDK build.


SciCrunch-approved resource citation: **Photographer, RRID:SCR_029476** ([resource resolver](https://scicrunch.org/resolver/SCR_029476)). Include the RRID alongside the DOI of the exact software release used in reproducible research. The RRID identifies the resource across versions; it does not replace the version DOI or imply scientific validation.

The primary author is [Carsten Hammer](https://orcid.org/0009-0005-1047-6381), ORCID [`0009-0005-1047-6381`](https://orcid.org/0009-0005-1047-6381).

Use GitHub's **Cite this repository** function or the metadata in [`CITATION.cff`](CITATION.cff). The project DOI [10.5281/zenodo.24334498](https://doi.org/10.5281/zenodo.24334498) represents all archived versions. For reproducible work, cite the version used; [Photographer 0.1.7](docs/releases/0.1.7.md#archive-and-citation) has DOI [10.5281/zenodo.24334499](https://doi.org/10.5281/zenodo.24334499). Machine-readable metadata is also available in [`codemeta.json`](codemeta.json) and [`.zenodo.json`](.zenodo.json).

## License

Photographer’s code is available under the [MIT License](LICENSE). The three lens calibration tables distributed with `cr3-processing` use CC BY-SA 3.0. [Lensfun data, attribution and license](canon-cr3-processing/src/main/resources/META-INF/lensfun/NOTICE.txt)
