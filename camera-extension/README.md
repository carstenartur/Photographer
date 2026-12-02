# Camera Extension Development

This experimental module contains a Java client for uploading and controlling independently developed camera-side modules, plus a separate native loader core. The existing Photographer application remains Java and does not depend on the native runtime.

**There is no installable Canon G5 X Mark II port.** The included POSIX reference runtime loads an actual native shared library on the development computer. It proves the Java/native protocol and module lifecycle, not a way to start code on a stock camera.

## Public surfaces

- `ModulePackage` creates and validates bounded, target-bound `.pcem` packages.
- `ExtensionClient` authenticates a session and implements status, deploy, stop and abort.
- `TcpFrameTransport` connects to an explicit running endpoint.
- `UsbFrameTransport` requires a Photographer capability descriptor and both advertised operations before transferring extension frames.
- `CameraExtensionCli` exposes these operations from Java.
- `native/include/pce.h` defines the portable C protocol/lifecycle core and platform hooks.

The ordinary Java build needs JDK 25 and Maven 3.9+, just like the host application:

```bash
mvn -B -pl camera-extension -am verify
java -jar camera-extension/target/camera-extension-cli.jar --help
```

Native development checks are opt-in:

```bash
mvn -B -pl camera-extension -am -Pcamera-extension-native verify
```

The profile additionally needs Python 3 and a POSIX C compiler. It builds and tests the native core, then runs Java against the real reference process. The [development guide](../docs/camera-extension/README.md) owns the workflow and limitations; the [protocol](../docs/camera-extension/protocol.md) owns byte layouts and state semantics.

See the [module map](../docs/developer/modules.md), [testing guide](../docs/developer/testing.md), [G5 X II porting prerequisites](../docs/camera-extension/g5x2-porting.md), and [source provenance](../docs/camera-extension/cleanroom.md).
