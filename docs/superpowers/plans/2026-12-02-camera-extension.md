# Independent camera extension implementation plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans. Steps use checkbox syntax for tracking.

**Goal:** Deliver an independently authored MIT loader core, host upload client and verifiable native development workflow, explicitly preserving the unresolved G5 X II hardware bootstrap.

**Architecture:** Freestanding C core validates authenticated protocol and module lifecycle; platform adapters own execution. Java 25 packaging/client/CLI uses TCP or advertised USB/PTP extensions. A POSIX reference adapter demonstrates actual native loading; it is not a camera emulator or evidence of Canon support.

**Tech Stack:** Java 25, C11, Maven, JUnit, existing camera-ptp; SHA-256/HMAC from published standards.

**Spec:** `docs/superpowers/specs/2026-12-02-camera-extension-design.md`; exact contract `docs/camera-extension/protocol.md`.

## Global Constraints

- Independent MIT implementation only; isolated implementers receive the project-owned specification and permitted standards, never ML/CHDK/Canon implementation.
- No guessed Canon addresses/opcodes, no flash writer, no unverified hardware claim.
- Java 25; C11 strict warnings; every verification accessible through Maven from a normal checkout.
- Maximum image 1048576, frame payload 4096, chunk data 1024; fixed 160-byte manifest and 176-byte runtime info; exact protocol above.
- Authenticated sessions, explicit host-reference opt-in, target-bound images and conservative native lifetime.
- User authorized implementation; no repeated approval for the documented reversible plan or isolated branch.

## Review Focus

- Incomplete or malicious lengths must fail before memory access/allocation; test truncation, padding and overflow.
- Lost activation acknowledgments or duplicate frames must not execute a module twice; test replay and reconnect STATUS.
- Failed start/stop must retain any possibly-live handle and backing memory; test FAULT recovery and disconnect.
- A stock camera must receive no speculative extension command; test absent/ambiguous advertisement and unavailable bounded I/O.
- Host-reference/ARM compile results must not enable G5 X II support; verify CLI diagnostics and documentation.

## Task 1: Portable native core and executable reference adapter

**Files:** create `camera-extension/native/include/`, `native/src/`, `native/tests/`, `native/reference/`, `native/examples/`, `scripts/build-native.py`.
**Consumes:** protocol and design. **Produces:** portable C core; loopback reference server accepting `--port 0 --key-file PATH`; a real sample shared object; deterministic native tests, strict native builds, optional freestanding ARM object check. Native artifacts under `camera-extension/target/native`.

- [x] Write failing native protocol/lifecycle/cryptographic known-answer tests.
- [x] Implement bounded framing, SHA-256/HMAC, session nonces and lifecycle callbacks from the specified protocol.
- [x] Implement POSIX reference adapter and sample module, keeping real dynamic-loading behavior separate from generic core.
- [x] Run native tests, exact warning gates and sanitizer checks where available; record commands and evidence.
- [x] Commit only task-owned native/script files and report reviewable limitations.

## Task 2: Java module, package/client/CLI and USB binding

**Files:** create `camera-extension/pom.xml`, Java main/test sources; modify root reactor, `camera-ptp` bounded-write/session seam and tests.
**Consumes:** protocol and existing MIT PTP code. **Produces:** `com.photographer.extension` public package/client types and CLI; TCP frame transport; gated advertised USB transport; Maven native profile (coordinated with Task 1's build script).

- [x] Write failing package/authentication/sequence/state/USB-gate tests.
- [x] Implement package creation/inspection and exact manifest/frame parsing using JCA SHA-256/HMAC.
- [x] Implement explicit TCP/USB selection, status/deploy/stop/abort and secret-file loading; require host-reference opt-in and report activation uncertainty.
- [x] Add bounded PTP data writes and an atomic extension request/response seam without altering normal capture semantics.
- [x] Run focused Maven tests; commit only owned files and report test evidence.

## Task 3: Cross-language acceptance and truthful product documentation

**Files:** new native interop tests in `camera-extension`; module README; `docs/camera-extension/README.md`, `cleanroom.md`, `g5x2-porting.md`; update canonical developer modules/testing/docs map, root README/TODO and product verification/CI as appropriate.
**Consumes:** Tasks 1 and 2 interfaces. **Produces:** actual Java-to-C deployment/stop/replacement evidence and clear contributor/user entry points.

- [x] Add Maven integration tests spawning the reference runtime and deploying the real shared object, including wrong key/target/digest, malformed transfer and reconnect status.
- [x] Record cleanroom inputs and coordinator source exposure; do not claim formal legal certification or hardware qualification.
- [x] Document copy-paste build/run commands, platform requirements, key provisioning, existing runtime prerequisite and missing G5 X II port evidence.
- [x] Run focused and canonical product verification; fix introduced failures and identify environmental blockers precisely.
- [x] Request independent whole-branch review, resolve material findings, and prepare the development branch for publication.

## Completion evidence

The implementation and scoped/final reviews are complete. The final Java/native profile passed 230 unit tests and seven actual native interoperability tests, plus the three native suites. Source and protocol are independent MIT project work, with published standards listed in the source record.

The broader product run passed its unit tests (2,050 recorded, five skipped, no failures or errors) but its database integration tests could not initialize Docker/Testcontainers in this workspace. Mockito required an environment-only startup agent; that same restriction and remedy were verified on the untouched baseline. No application source was changed for the environment. The Docker POM-only build layer was validated, but a complete image build was not possible here.

Actual G5 X II startup, native firmware hooks and physical USB/WLAN operation remain implementation prerequisites in `docs/camera-extension/g5x2-porting.md`. A host reference and an ARM object compile do not satisfy them.

## Delivery decision (2026-12-02)

The user authorized publishing `feat/mit-camera-extension` as a development branch and explicitly requested no pull request. Keep the implementation available on that branch; creating a PR, merging and releasing are outside this delivery step.
