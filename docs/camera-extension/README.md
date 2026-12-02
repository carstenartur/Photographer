# Experimental Camera Extension Development

Photographer's Java extension client packages, authenticates, transfers and controls native modules for an already running compatible runtime. The separate C core is intended for a future camera-side adapter. Its current POSIX reference adapter executes real native code on the development computer.

**This is not an installer, firmware replacement or working G5 X Mark II port.** No stock-camera execution entry point, USB runtime binding or WLAN listener is supplied. The [porting checklist](g5x2-porting.md) records the missing work. Normal CCAPI/PTP capture and the Java application do not require this module or a C compiler.

## What runs where

| Component | Execution location | Responsibility |
| --- | --- | --- |
| Java client and CLI | Development computer | Package validation, authenticated sessions, bounded TCP/USB transfer and lifecycle control. |
| Portable C core | Reference process now; a verified camera adapter later | Authenticate commands, validate the exact target and image digest, manage staging and module ownership. |
| POSIX reference adapter | Development computer only | Load a shared library, call its start/stop functions and release it after a successful stop. |
| G5 X II adapter | Not implemented | Bootstrap, native module format/linking, memory permissions, platform services, transport endpoints and safe quiescence. |

C is an implementation choice for the native core. It is not used for the host application or required merely to send bytes over USB/WLAN. Running Java bytecode on the camera would require a suitable JVM or a separately verified ahead-of-time toolchain; this project supplies neither.

## Build and verify

From the repository root:

```bash
# Java client, packages, transports and CLI; no C build.
mvn -B -pl camera-extension -am verify

# Optional native core tests and Java-to-native integration.
mvn -B -pl camera-extension -am -Pcamera-extension-native verify
```

The optional profile requires Python 3, a POSIX environment and a C compiler with shared-library support. Generated binaries stay under `camera-extension/target/native`. It is the same Maven profile used by CI; there is no CI-only implementation.

`ARM_CC` may name an ARM cross-compiler for an additional freestanding core compilation. Such an object file does not establish the camera's instruction set, ABI, memory layout or boot method, and cannot be installed as camera firmware.

## Run the native reference from Java

Only load code you control: the reference process executes a module with its own operating-system permissions. It binds loopback and requires a randomly provisioned key. It is a development executable, not a sandbox. Its socket I/O has a deadline, but trusted module callbacks run synchronously and can block the process; the client timeout still ends the Java-side wait.

After the native-profile build, generate a new key and package the sample module:

```bash
java -jar camera-extension/target/camera-extension-cli.jar keygen \
  --key-file camera-extension/target/reference.key

java -jar camera-extension/target/camera-extension-cli.jar package \
  --model PhotographerReference --firmware posix-v1 \
  --architecture native-dso-v1 --module-id sample-v1 \
  --image camera-extension/target/native/sample-module.so \
  --output camera-extension/target/sample.pcem

java -jar camera-extension/target/camera-extension-cli.jar inspect \
  --package camera-extension/target/sample.pcem

camera-extension/target/native/pce-reference \
  --key-file camera-extension/target/reference.key --port 0
```

The server prints `PCE_PORT=<port>`. In another terminal, replace `PORT` below with that number:

```bash
java -jar camera-extension/target/camera-extension-cli.jar status \
  --transport tcp --host 127.0.0.1 --port PORT \
  --key-file camera-extension/target/reference.key

java -jar camera-extension/target/camera-extension-cli.jar deploy \
  --transport tcp --host 127.0.0.1 --port PORT \
  --key-file camera-extension/target/reference.key \
  --package camera-extension/target/sample.pcem --allow-host-reference

java -jar camera-extension/target/camera-extension-cli.jar stop \
  --transport tcp --host 127.0.0.1 --port PORT \
  --key-file camera-extension/target/reference.key

java -jar camera-extension/target/camera-extension-cli.jar abort \
  --transport tcp --host 127.0.0.1 --port PORT \
  --key-file camera-extension/target/reference.key
```

The reference identifies itself as `HOST_REFERENCE`. Deployment requires `--allow-host-reference`. The sample's successful start diagnostic is `4242`. STOP returns the runtime to READY after releasing the loaded module; ABORT removes the staged image and returns EMPTY. A replacement cannot implicitly stop an active module.

Keys are exactly 32 random bytes. `keygen` requires POSIX file-permission support, creates an owner-only file and refuses to overwrite an existing file. Package creation also requires a new output path. Keep the key outside source control. `--timeout-ms` controls the bounded transport transaction deadline; its default is 5000 ms.

## USB and future WLAN use

For a runtime that actually implements the [USB binding](protocol.md#transport-bindings), the Java CLI accepts `--transport usb --key-file FILE`. It requires exactly one Canon PTP candidate. The client reads DeviceInfo and checks the exact Photographer extension descriptor and both advertised vendor operations before sending any extension frame. Existing Canon vendor extensions do not satisfy this check. Both bounded writes and bounded reads are mandatory.

The TCP transport can use an explicit non-loopback host for a future adapter. It does not enable Wi-Fi, install an endpoint or enter execution mode on a stock camera. The supplied reference server only listens on loopback.

## Failure and recovery

An incomplete transfer is discarded when its connection closes. An already committed or running module is retained. If the START response is lost, the Java API reports `ActivationUncertainException` and does not automatically repeat START on a new connection. Reconnect, authenticate, and inspect STATUS, including the module ID and image digest, before deciding what to do next.

If platform start/stop fails while a handle may still be in use, the runtime enters FAULT and retains the handle and backing image. It cannot accept a replacement or discard live memory. STOP can attempt recovery; successful cleanup must be guaranteed by the platform adapter.

HMAC-SHA-256 authenticates the controller and message contents, and SHA-256 verifies the complete staged image. This does not encrypt traffic, sandbox a native module, provide separate publisher identities or enforce persistent rollback protection. The [protocol specification](protocol.md) defines these boundaries precisely.

## Provenance and hardware status

The wire format, Java implementation and native core are project-owned MIT work. They are not a Magic Lantern fork. The [source record](cleanroom.md) explains permitted references and the limits of that development separation. Completing a hardware port requires the evidence in the [G5 X II checklist](g5x2-porting.md).
