# G5 X Mark II Porting Prerequisites

**Status: no hardware adapter or stock-camera bootstrap is implemented or verified.** The Java client and POSIX reference are useful development components, but neither makes an unmodified G5 X Mark II execute uploaded code.

The first unresolved dependency is a reproducible way to start independently authored code on the exact camera firmware. USB/WLAN transport alone does not establish that ability. A RAM-resident design could avoid persistent firmware writes after a valid entry point exists; it does not remove the need for that entry point after a cold boot.

## Required evidence and implementation

| Area | Required before hardware deployment | Current evidence |
| --- | --- | --- |
| Exact target | Camera model, full firmware identity and reproducible device identity. | No attached camera; no accepted runtime target identity. |
| Initial execution | Documented, independently reproduced startup path and bounded recovery procedure for this firmware. | Not established. |
| CPU and ABI | Instruction set, calling convention, compiler configuration and native module format. | A generic ARM object compile is only a portability check. |
| Memory and linking | Verified executable regions, allocation, relocation, permissions and cache maintenance. | No camera addresses, linker script or allocator hooks. |
| Firmware services | Independently identified services needed by the chosen feature, with ownership and failure rules. | No camera firmware calls wired into the core. |
| Randomness and provisioning | A reliable nonce source and secure owner-key provisioning/storage. | POSIX reference only; no camera implementation. |
| USB | Runtime capability descriptor, advertised send/receive operations, bounded endpoints and session serialization. | Java binding tested against host-side transports; camera endpoint absent. |
| WLAN | A camera-side authenticated stream endpoint and documented connection lifecycle. | Java TCP client exists; camera endpoint absent. |
| Start/stop safety | Hooks that account for every callback, task, timer and in-flight call before unload. | Native reference shared-library lifecycle only. |
| Recovery | Evidence for failed transfer, wrong target, lost START response, failed STOP and power cycling. | Automated native reference checks; no physical camera results. |
| User release | Model/firmware-specific acceptance record and explicit supported feature list. | No deployable camera package or support claim. |

## Suggested order on real hardware

1. Record the exact device/firmware identity and the authorized, reproducible startup method. Keep proprietary firmware material and private manuals out of the repository.
2. Start a minimal independently authored module that exposes a harmless, observable identity/status result. Record the actual loading method and recovery behavior.
3. Implement platform memory/linking and cryptographic provisioning hooks; verify rejection of incorrect targets and packages before exposing transfer operations.
4. Implement one transport binding, initially USB, and exercise bounded cancellation, disconnect and reconnect with the Java client.
5. Demonstrate one useful camera feature and a provably quiescent STOP. Add WLAN only after the execution and lifecycle foundation is established.

Each accepted result must name the firmware, connection mode, test procedure, observed output and remaining limitation. Host-reference results are not substitutes for these measurements. Protocol runtime kind `HARDWARE_ADAPTER` is descriptive and never certifies compatibility by itself.
