# Photographer Camera Extension Protocol 1

This is a new project-owned experimental protocol, not a Canon or Magic Lantern protocol. Its implementation requires an already running extension. It supplies no stock-camera bootstrap and no flash-writing command. All integers are unsigned big-endian. Cryptographic byte strings are raw bytes, not hex.

## Frames and authenticated session

A frame is a 16-byte header, payload, and 32-byte HMAC-SHA-256 tag over header followed by payload. Header: ASCII `PCE1` (4), version `1` (u8), flags (u8: request 0, response 1), operation (u16), sequence (u32), payload length (u32). Maximum payload is 4096. Reject all other flags/version/magic, length mismatch, oversized length and response reflection. Compare tags in constant time. Authentication failures close the session without processing a command.

The provisioning key is exactly 32 random bytes. No key is included on the wire. HELLO (operation 1, sequence 0) carries a fresh client nonce of 32 bytes and is authenticated with the provisioning key. The runtime obtains a fresh 32-byte server nonce from its platform random-source hook; absence or failure of this hook is fatal. Derive the session key as HMAC-SHA-256(provisioning key, ASCII `PhotographerExtension/v1/session` || client nonce || server nonce). The HELLO response contains result u32, server nonce (32), runtime info (176), and is authenticated with the derived session key. The client derives it from its own nonce and the received server nonce, then validates the entire response before trusting any information.

All later requests/responses use the session key, begin at sequence 1 and strictly increment. Repeating the immediately previous request byte-for-byte returns its cached response without executing again. A different request at the same sequence, an older sequence or overflow is fatal. HELLO is accepted only for a new session. A new connection authenticates afresh. Retrying START automatically on a new connection is prohibited; use STATUS to determine the outcome.

HMAC authenticates and detects alteration; it does not encrypt module contents. A future confidentiality layer must preserve these message/lifecycle checks. Version 1 uses one provisioned controller key; it does not implement a separate publisher-signing infrastructure or persistent anti-downgrade counter.

## Module package

A `.pcem` package contains an exact 160-byte manifest followed by the exact image length. No trailing bytes are allowed. Manifest layout:

| Offset | Width | Value |
| --- | --- | --- |
| 0 | 4 | ASCII `PCM1` |
| 4 | 2 | format version 1 |
| 6 | 2 | module ABI 1 |
| 8 | 4 | image length, 1..1048576 |
| 12 | 4 | reserved flags, zero |
| 16 | 32 | exact model |
| 48 | 32 | exact firmware identity |
| 80 | 16 | exact architecture/format identity |
| 96 | 32 | module ID |
| 128 | 32 | SHA-256 of image |

String fields are nonempty ASCII `[A-Za-z0-9._-]`, terminated by at least one NUL and zero-padded through the fixed width. Aliases, whitespace, unterminated strings, nonzero padding and truncation are invalid. Canonical model names are protocol identities chosen by a verified platform adapter, not guesses from marketing names. No load address or caller-controlled entry point is transmitted. ABI 1 delegates image-format validation and native linking to the target adapter.

## Runtime information

Every ordinary authenticated response payload is result u32 followed by 176 bytes of runtime information. Runtime info layout:

| Offset | Width | Value |
| --- | --- | --- |
| 0 | 4 | maximum image bytes |
| 4 | 4 | maximum chunk data bytes |
| 8 | 4 | lifecycle state |
| 12 | 4 | runtime kind: 0 unavailable, 1 host reference, 2 hardware adapter |
| 16 | 2 | ABI 1 |
| 18 | 2 | reserved zero |
| 20 | 32 | model |
| 52 | 32 | firmware |
| 84 | 16 | architecture/format |
| 100 | 32 | current module ID, all zero if none |
| 132 | 4 | received image bytes |
| 136 | 4 | declared image bytes |
| 140 | 4 | last platform result |
| 144 | 32 | current image SHA-256 (manifest bytes 128..159), all zero if none |

Runtime kind is descriptive, not certification. A hardware adapter still requires independent evidence; no existing Canon model is enabled by this protocol document. CLI host-reference deployment requires `--allow-host-reference` explicitly.

## Commands and states

States: EMPTY=0, RECEIVING=1, READY=2, ACTIVE=3, FAULT=4. Results: OK=0, UNSUPPORTED=1, INVALID_STATE=2, BAD_MANIFEST=3, WRONG_TARGET=4, TOO_LARGE=5, BAD_OFFSET=6, BAD_DIGEST=7, PLATFORM_ERROR=8. Protocol/authentication/sequence failures have no normal reply and close the connection.

A known operation with a malformed payload length or shape is a fatal protocol error: close the connection without executing the operation. An unknown operation receives UNSUPPORTED with unchanged runtime state. Manifest fields and image content are semantic command validation, so their documented BAD_MANIFEST, WRONG_TARGET, TOO_LARGE or BAD_DIGEST results remain ordinary authenticated replies.

| Operation | Request payload | Semantics |
| --- | --- | --- |
| 1 HELLO | client nonce (32) | Establish a fresh authenticated session. |
| 2 BEGIN | manifest (160) | Only EMPTY/READY. Validate fully before replacing staged data; exact target and ABI required. |
| 3 WRITE | offset u32 + 1..1024 image bytes | Only RECEIVING; contiguous offsets, no overflow or overrun. |
| 4 COMMIT | empty | Require exact total length and digest; enter READY. Digest mismatch wipes staging and enters EMPTY. |
| 5 START | empty | Only READY. Invoke platform activation once; no implicit unload/replacement. |
| 6 STOP | empty | ACTIVE/FAULT: platform must quiesce and unload. Success returns READY; failure retains handle and enters FAULT. EMPTY/READY STOP is a successful no-op. RECEIVING is invalid. |
| 7 STATUS | empty | Report authenticated state; no activation side effect. |
| 8 ABORT | empty | RECEIVING/READY/EMPTY: wipe staging and return EMPTY. ACTIVE/FAULT: reject. |

The platform activation hook returns an explicit success/failure status and an opaque handle. A separate unsigned diagnostic value becomes lastPlatformResult; a nonzero diagnostic does not itself mean failure. Success requires a non-null handle. A failure with a handle means ownership is uncertain: retain it and enter FAULT. Failure without a handle leaves READY. STOP success must guarantee all module callbacks/threads/timers/in-flight calls are drained and the handle released. A failed STOP retains the handle and image. The core never frees such memory speculatively.

Closing a session wipes its keys and aborts incomplete RECEIVING bytes, but preserves READY/ACTIVE/FAULT runtime state. One controller connection and one image exist at a time. Runtime destruction requires successful STOP or process/device termination; the reference process may terminate after reporting a retained fault.

## Transport bindings

TCP: one ordered frame stream, explicit host and port, bounded connect/read/write lifetime. Read the fixed header and reject an invalid payload length before allocating/reading a body. A reference server binds loopback only and reports an OS-selected port; no default WLAN listener is installed on a camera.

USB/PTP: read normal DeviceInfo first. Require the vendor-extension description to contain exactly one token `PhotographerExtension/1;send=HHHH;receive=HHHH`. Both values must be uppercase four-digit hex, distinct, in the PTP vendor operation range `0x9000`–`0x9FFF`, and listed in OperationsSupported. These are runtime-advertised Photographer operations. Send one request frame using the advertised data-out operation and read the matching response using the advertised data-in operation while holding one PTP-session transaction ownership boundary. Require bounded writes and bounded reads. Do not send custom operations to a device lacking the descriptor. The runtime must implement this binding before real USB support can be claimed.

## Permitted technical references

- FIPS 180-4 (SHA-256): https://doi.org/10.6028/NIST.FIPS.180-4
- RFC 2104 (HMAC construction): https://www.rfc-editor.org/rfc/rfc2104
- RFC 4231 (HMAC-SHA-256 known-answer vectors): https://www.rfc-editor.org/rfc/rfc4231
- [PIMA 15740:2000](https://people.ece.cornell.edu/land/courses/ece4760/FinalProjects/f2012/jmv87/site/files/pima15740-2000.pdf), §9.3.1 for session transaction identifiers and §10.2 and Table 18 for the vendor operation range.
- Photographer's existing MIT `camera-ptp` interfaces and platform-neutral PTP framing.

The frame/package layouts, lifecycle and limits above are original project design. They must not be presented as reverse-engineered Canon functionality.
