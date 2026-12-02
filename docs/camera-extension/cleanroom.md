# Camera Extension Clean-Room and Source Record

The current module is an independently implemented Photographer protocol, Java client and package tool, portable C core, and POSIX reference adapter. The new project source is distributed under Photographer's [MIT license](../../LICENSE). The executable reference loads the project's own sample native module on a development computer.

**An independent implementation is feasible and exists for this generic foundation. A working G5 X Mark II port does not yet exist in this branch.** Its unresolved startup path and firmware services are concrete hardware-porting dependencies. This extension implements no Canon bootstrap or camera firmware address map and includes no Canon firmware image, copied camera loader or private Canon manual.

## Design and implementation inputs

| Component | Technical inputs |
| --- | --- |
| Frame format, manifest and lifecycle | Original project design in [protocol.md](protocol.md). |
| Java package and client | That specification, Java standard cryptographic/network APIs, and existing Photographer MIT interfaces. |
| USB host adapter | Existing Photographer `camera-ptp` transport and session types, the project-defined capability token and operations, and [PIMA 15740:2000](https://people.ece.cornell.edu/land/courses/ece4760/FinalProjects/f2012/jmv87/site/files/pima15740-2000.pdf) §9.3.1, §10.2 and Table 18. |
| USB cancellation and interface ownership | Existing Photographer transport code and local `javap` inspection of the shipped `usb4java-javax 1.3.0` dependency to verify cancellation waits and interface-claim behavior. The resulting changes retain a pending claim until cleanup completes and prevent releasing a claim this caller did not acquire. |
| SHA-256 | [NIST FIPS 180-4](https://doi.org/10.6028/NIST.FIPS.180-4). |
| HMAC | [RFC 2104](https://www.rfc-editor.org/rfc/rfc2104). |
| Cryptographic known-answer checks | [RFC 4231](https://www.rfc-editor.org/rfc/rfc4231) and standard SHA-256 vectors. |
| Native reference adapter | POSIX process, file, socket and dynamic-library interfaces. |

The original native and Java implementation tasks started in fresh contexts without the preceding feasibility-research conversation. Their inputs were the project specification, applicable standards and existing MIT project interfaces. Third-party camera-loader implementation source was not supplied to those tasks. Subsequent compatibility inspection of the existing USB dependency is identified separately in the table above. Cross-language tests compare the independently written implementations and execute the project's own sample native module.

## Earlier research and development separation

Before implementation, the coordinating assistant viewed public Magic Lantern/CHDK documentation and boot/loading examples to investigate existing capabilities and the missing G5 X II support. Retained research references include the [Magic Lantern architecture overview](https://github.com/reticulatedpines/magiclantern_simplified/blob/dev/developer_guide/03_00_architecture.md), [PTP-CHDK documentation](https://magiclantern.fandom.com/wiki/PTP-CHDK), and [CHDK PTP extension documentation](https://chdk.fandom.com/wiki/PTP_Extension).

Those implementation examples were not passed to the original native or Java implementers. Their specification was Photographer's own [wire contract](protocol.md), rather than a translation of a third-party loader. This records the actual separation of research and implementation; it does not assert that every participant was unexposed to the earlier research.

The supplied execution adapter uses POSIX files, sockets and dynamic linking. It does not call Canon firmware services. The USB client requires the Photographer runtime's own advertised operations; it does not assume that stock Canon firmware already implements them.

## Rules for the camera-specific implementation

A future camera adapter must have its own recorded technical inputs and hardware evidence before it is included:

1. Record the source and method for each startup, ABI, memory and firmware-service requirement. Separate observed behavior and interface facts from third-party implementation material.
2. Give the implementation task a functional specification and permitted inputs. Do not supply copied Canon, Magic Lantern or CHDK loader code, translated implementation fragments, or a patch to be relabelled as MIT.
3. Implement the platform hooks independently and verify them against the exact camera model and firmware. Record the startup and recovery observations specified in [g5x2-porting.md](g5x2-porting.md).

The MIT license applies to this project's own source. Existing third-party dependencies retain their respective licenses. Studying or reusing a dependency does not change its license, and a future decision to incorporate third-party source requires a separate license-compatible decision.
