# Independent camera extension and runtime upload

## Intent and authorized scope

Implement Carsten's request for an independent MIT camera extension that can receive new code over USB or WLAN. The existing Photographer project supplies the host and USB/PTP foundations. The first usable development deliverable must execute a real native test module through the same portable loader core and authenticated host protocol, without pretending that a host test is a Canon hardware test.

No native execution entry, memory map, firmware identity, random source, transport hook or safe unload mechanism has been established for the G5 X Mark II. Those are explicit hardware prerequisites. No installable G5 X II binary or Canon flash writer may be advertised or produced from guessed addresses. Preparing a package for a target is not proof of that target's support.

## Chosen approach

Use a small freestanding C11 loader core and a Java 25 client in a new `camera-extension` module. The core receives authenticated bounded requests, validates a target-bound module manifest and digest, and delegates actual native loading and quiescent unloading to platform hooks. A POSIX host reference adapter executes a real independently authored shared-library module. It identifies itself as a host reference, requires an explicit CLI opt-in, and is a developer tool only.

The Java client provides package/inspect/status/deploy/stop/abort operations. TCP is the transport for a future WLAN runtime and for the loopback reference adapter. USB reuses Photographer's existing PTP ownership and bounded transport. Custom PTP operation codes must be explicitly advertised in a Photographer extension descriptor and in the device operation list; no Canon opcode is guessed or probed. Stock devices fail before extension writes.

Alternatives considered: an ML fork does not meet the independent MIT goal; replacing Canon firmware is unnecessarily broad; an isolated host simulator alone would not exercise a native loader or native module lifetime. A complete live replacement of the running core is deferred: version 1 reloads stopped modules, and changes to the core require a restart.

## Binding constraints

- All new implementation code is MIT and independently authored from the project-owned protocol and permitted standards. No ML/CHDK/Canon implementation snippets are implementation inputs. No CR3/CRX semantic changes.
- All builds and checks are invocable from a normal checkout with Maven. Java 25; native core C11 with warnings treated as errors. Native reference checks use an explicit Maven profile and a POSIX C toolchain; the normal Java build remains portable.
- Exact wire format and lifecycle are specified in `docs/camera-extension/protocol.md`.
- Authentication uses a user-provisioned 32-byte key, HMAC-SHA-256 and fresh nonces. No default key, key in argv, secret in logs, unchecked frame lengths, arbitrary memory addresses or automatic flash operations.
- SHA-256/HMAC C code may be independently implemented from FIPS 180-4/RFC 2104 and verified against standard vectors plus Java's JCA. It may not be copied from another implementation.
- Single staged image and single active module per runtime. Maximum image 1 MiB, frame payload 4096 bytes, chunk data 1024 bytes. All size and offset checks precede writes or allocations.
- Manifest binds exact model, firmware, architecture, ABI and image digest. Unknown or mismatched identities fail closed.
- A platform hook owns executable mapping and native lifetime. The generic core never casts untrusted image bytes to a function pointer.
- Failed or incomplete activation/stop with a retained handle enters FAULT and retains backing memory. Disconnect does not free an active module. STOP must finish quiescence before release.
- Replay, reflection, duplicate START and lost activation responses must not result in duplicate execution. Uncertain network outcomes are reported as uncertain and reconciled through authenticated STATUS.
- No completion claim for G5 X II, USB hardware or WLAN hardware without recorded physical tests naming model, firmware and link.

## Public surfaces and integration

New module `camera-extension`: framework-free client, package format, CLI, native core and host development adapter. It depends on `camera-ptp` for the USB adapter, not on Spring or CR3 internals. Existing normal camera control is unchanged. No web button promises an unavailable camera bootstrap; the documented developer CLI is the initial interface.

Maven `-Pcamera-extension-native` builds/runs native tests and Java-to-C loopback integration. A second property may request an ARMv7-A freestanding object compilation when an ARM compiler is installed; that object is compilation evidence only, not a G5 X II image. Canon-specific bootstrap work is recorded with exact missing evidence in a porting guide.

## Acceptance

1. Independently generated manifest/frame vectors interoperate between Java and C.
2. Java deploys a real native sample through TCP; the sample starts, reports a deterministic result, stops, and can be replaced. STATUS remains accurate across reconnects.
3. Wrong keys/target/digest, replay, reflected frames, oversized/truncated input, partial upload, duplicate activation and failed teardown are rejected or retained safely.
4. USB adapter tests show stock devices receive no custom writes and advertised devices use only their advertised operations with bounded I/O and session ownership.
5. Canonical docs describe what works, what was tested and what still requires a real G5 X II. The PR remains explicit about the incomplete hardware milestone.
