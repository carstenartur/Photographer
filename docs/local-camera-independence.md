# Local camera workflows and qualification

Photographer runs camera control, retained originals and supported RAW processing on the user's machine. Its own authentication protects the local application. These workflows do not require a Canon cloud account. The [implementation plan](superpowers/plans/2026-12-01-local-camera-independence.md) identifies the existing foundations and the additions.

| Recommended workflow | Implementation | Entry point and practical boundary |
| --- | --- | --- |
| Camera control without a proprietary desktop program | Existing CCAPI and USB/PTP backends, shared ownership strengthened | **Cameras**. The camera must expose the operation in its current mode. |
| Local original import and independent backup | Added durable queue, byte verification, deduplication and optional second storage | **Cameras → Import originals**, then **Originals** for history. Retry restarts a partial transfer safely; verified originals remain usable if backup fails. |
| Inspect RAW Burst samples and additional sensor data | Added validated sample tables, sensor selection and indexed decoding | **Inspect RAW frames** in imports, recipes and gallery. A real camera-created burst roll remains unqualified. |
| Portable RAW outputs and open application integration | Existing DNG and ImageIO extended with selection; CLI ranges and ImageJ sequences added | Native TIFF, encoded CRX, eligible calibrated DNG, developed PNG/JPEG. An encoded payload is not a standalone CR3 container. |
| Guided framing and reusable reference overlays | Added shared guided preview with presets | **Cameras → Live view & OBS**. Overlays are display aids; original files remain unchanged. |
| Clean local OBS view and multiple cameras | Added scoped OBS login and up to four requested profiles | Copy the clean source URL and sign in through OBS Interact. Physical aliases share one producer. Actual camera output determines cadence and dimensions. |
| Exposure brackets and reusable capture automation | Fixed real EV application/readback; added saved recipes | **Capture recipes**. Combine exact EV offsets, relative focus steps, settling and repeats. Restoration failures are explicit. |
| Focus stacks, astro and local bird-trigger capture | Existing engines reused | Their existing pages. These are not duplicated by recipes. |
| Understand actual camera support | Added a user-facing view over existing capability diagnostics | **Cameras → Capabilities**. Unknown capability information is distinct from unsupported operations. |
| Local installation with persistent data | Added local profile, shell/PowerShell launchers and portable Maven archive | [Quickstart](quickstart.md). Java 25 is required; drivers and device permissions remain platform-specific. |

## Verification boundaries

Software tests cover transport bounds, interrupted transfers, account ownership, preview lifetimes, actual exposure ordering, durable history and RAW source selection. The packaged browser checks use the application's mock camera; they exercise the delivered application rather than a physical camera.

Both sensor mosaics in the fixed Canon EOS R Dual Pixel RAW reference matched all 24,806,400 native sample values. The [RAW evidence record](cr3-results/2026-12-01-raw-samples/README.md) identifies inputs, provenance, independent black-box references and limitations. Burst indexing also has synthetic three-frame controls. These controls do not establish camera-created burst compatibility or optical refocusing behavior.

New physical-camera, firmware, Windows/macOS USB-driver and native OBS qualification requires a recorded device test. Exposure compensation currently uses exact advertised CCAPI operations in P, Av or Tv. USB recipes can use ordinary capture and supported focus commands; this change does not add an unverified USB exposure writer.

The product uses accessible camera operations and user-owned image files. It does not modify camera firmware, defeat paid feature activation, disable thermal protection or reproduce Canon DPP algorithms. Clean-room decoder changes follow the [project evidence process](cleanroom/README.md). This describes the implementation boundary, not a blanket legal opinion about every device or jurisdiction.
