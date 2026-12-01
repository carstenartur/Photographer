# GitHub quality and automated release safeguards

The maintainer approved the repository-settings audit in the conversation on 30 November 2026 and asked for implementation. Releases remain automatic and use Maven Release Plugin `release:prepare` and `release:perform`, with the next development version returned through a pull request. The existing protected `main` branch must not gain a bypass.

## Approach

Preserve the existing Maven-driven release and strengthen its GitHub integration. An always-reported CI check evaluates the existing product, frontend, packaged-browser and documentation checks. Separate untrusted build execution from publication privileges, pin actions, and cover external contributions with security analysis. Publish a GitHub release only after all intended release assets are attached and verified. Apply dependent repository policies only after their workflow changes are integrated.

Simply enabling every setting immediately would block existing uploads and actions. Replacing the Maven release process would duplicate established versioning logic. Neither is part of this implementation.

## Requirements

- Preserve MIT licensing, contribution provenance and CR3 clean-room requirements; clarify contributor authority without imposing a CLA, DCO or copyright transfer.
- Keep builds and checks executable from a checkout; provide Maven entry points for new verification logic.
- Keep automatic releases, GitHub release assets, Central publication, GHCR and Fiji distribution working with protected `main`.
- Require CI outcomes deliberately, including docs-only skips, dependency failures and cancelled jobs.
- Use minimal workflow token permissions; keep the automatic next-development PR working.
- Pin existing actions to reviewed full commit SHAs and allow only the actions actually used.
- Add frontend dependency maintenance, dependency review and fork-safe CodeQL scanning; investigate the duplicate Java classes warning without hiding product code.
- Add a tag rule for creation-compatible, non-replaceable `v*` tags and immutable future releases after upload-order changes.
- Configure a release environment with allowed source refs, retaining automation without a manual approval step.
- Enable private vulnerability reporting, strict up-to-date checks and appropriate general merge options; preserve existing protections and avoid artificial human-review requirements for a single maintainer.

## Verification

Exercise meaningful CI outcome and publication ordering/retry cases locally, validate workflow structure and pinned references, inspect the pull request and exact required checks, then verify the persisted repository settings. Do not publish a real release solely to test these changes. Report any unavailable external checks or secret-migration requirement explicitly.
