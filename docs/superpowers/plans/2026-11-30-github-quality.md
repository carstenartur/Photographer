# GitHub Quality Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development to implement this plan task-by-task. Steps use checkbox syntax for tracking.

**Goal:** Enforce the approved OSS quality settings while preserving automatic Maven releases.

**Architecture:** Repository-owned validation and publication helpers carry executable logic. Workflows orchestrate those helpers with minimal permissions. Repository settings are activated after their prerequisites exist.

**Tech Stack:** Maven Release Plugin, Python unittest, GitHub Actions and rulesets.

**Spec:** `docs/superpowers/specs/2026-11-30-github-quality-design.md`

## Global Constraints

- Preserve Maven Release Plugin `release:prepare` and `release:perform`; never push directly to protected `main` or add a main bypass.
- Preserve automatic next-development PR creation and automated publication without new manual approval gates.
- All essential verification must remain available from a normal checkout; new helper tests get a Maven entry point.
- Do not publish a real release or change contributor licensing beyond clarification of existing MIT contribution terms.
- Keep commits focused and retain existing clean-room/provenance requirements.

## Review Focus

- Docs-only PR: docs validation must pass, and only intentional product/frontend/Docker skips are accepted.
- Failed or cancelled prerequisite: the final required CI job must fail rather than disappear.
- Immutable release: all intended JAR and Fiji archive assets precede publication; retries do not mutate a published release.
- External fork: CodeQL/dependency checks must run without repository secrets or write access to repository contents.
- Release source identity: source branch, stable tag, next-snapshot branch and downstream artifacts must retain existing integrity checks.

### Task 1: Automatic release publication and protection compatibility

**Files:** `scripts/release_handoff.py`, `scripts/publish_cr3_fiji_site.py`, their focused tests, `.github/workflows/deploy-release.yml`, `.github/workflows/cr3-fiji-distribution.yml`, `.github/workflows/cr3-central-release.yml`, release documentation as necessary.

**Interfaces:** Retain existing stable SHA/tag/snapshot outputs. Draft publication must be completed only after all intended release assets are verified. All publishing jobs use the `release` environment and only trusted refs.

- [ ] Inspect release event chains and current tests before choosing the smallest compatible draft/upload/publish design.
- [ ] Add failing behavioral tests for draft asset ordering, retries and immutable existing releases.
- [ ] Implement and verify the automatic flow without real publication.
- [ ] Update developer release documentation and commit the task.

### Task 2: Complete CI and security checks

**Files:** `.github/workflows/ci.yml`, `.github/workflows/cr3-benchmark.yml`, `.github/dependabot.yml`, new CodeQL/dependency-review workflows and configuration, CI outcome helper/tests, `pom.xml`, `frontend-web/pom.xml` if needed, CI documentation as necessary.

**Interfaces:** A stable required check named `Required checks` evaluates the four existing CI jobs. Security checks retain stable names and cover fork PRs. The `release` environment is owned by Task 1/root settings.

- [ ] Add failing tests for the CI outcome cases in Review Focus, then implement the helper and always-running final CI job.
- [ ] Separate benchmark computation from write-enabled Pages publication.
- [ ] Add npm maintenance, dependency review and CodeQL; resolve Java duplicate extraction by correct source selection, preserving runtime/test coverage.
- [ ] Add a Maven entry point for helper verification and ensure existing frontend validation remains locally reproducible.
- [ ] Verify changed workflows and commit the task.

### Task 3: Action dependencies, contribution terms and repository settings

**Files:** Action references across `.github/workflows`, `CONTRIBUTING.md`, repository-quality documentation.

- [ ] Resolve existing action versions to canonical commit SHAs, pin them and verify the complete used-actions inventory.
- [ ] Clarify MIT rights and third-party notices in contribution rules.
- [ ] Enable private reporting and restricted default token permissions; retain automatic PR creation.
- [ ] After integration, configure strict `main` checks, CodeQL protection, tag protection, action allowlist/SHA enforcement, merge options and immutable releases.
- [ ] Verify persisted settings and independently review the combined change; report tests and remaining limitations.

### Follow-up: Reproduce CodeQL from a checkout through Maven

The user approved the CodeQL configuration migration on condition that the actual
analysis can be reproduced through Maven from a checkout. Helper tests alone do
not satisfy that condition. The existing PR's five advanced analyses finish but
GitHub rejects their results while Default Setup remains enabled.

- [x] Add a `codeql` Maven profile that runs all five languages with the existing
  source configuration and a checksum-verified, pinned CodeQL CLI/query bundle.
- [x] Use the same Maven command in CI; retain only SARIF upload as a GitHub step.
- [x] Fail the local command for analysis errors, high/critical security findings
  and ordinary error findings. Document the difference from GitHub's PR baseline.
- [x] Test the runner's failure behavior and run real scans locally through Maven.
- [ ] Independently review and update the existing PR, then complete the approved
  Default-to-Advanced migration and verify the new PR checks.
