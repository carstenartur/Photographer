# Continuous Integration

This repository keeps test logic in Maven, npm, Python and Docker commands that
can be executed from a normal checkout. GitHub Actions orchestrates those commands;
it is not the only supported execution environment.

## Local verification

Run the project verification script for Java product changes.

```bash
bash scripts/verify-product.sh
```

Run the Markdown and ownership checks directly for documentation changes.

```bash
python3 scripts/test_validate_documentation.py
python3 scripts/validate_documentation.py .
```

Run the repository-owned CI and release helper tests through Maven. This profile
runs Python's unittest discovery without building the Java reactor.

```bash
mvn -B --no-transfer-progress -N -P repository-checks verify
```

The frontend's tests, lint checks and production build also have a Maven entry
point. The existing npm commands remain available for focused frontend work.

```bash
mvn -B --no-transfer-progress -pl frontend-web -P frontend-checks verify
```

Use the [testing guide](testing.md) for the frontend and packaged-browser smoke commands.

To verify the installed CR3 artifacts against the isolated Maven consumer, stage the six Maven libraries with JDK 25, then run the smoke module with JDK 21.

```bash
mvn -B --no-transfer-progress install \
  -DskipTests \
  -pl canon-cr3-container,canon-cr3-metadata,canon-cr3-codec,canon-cr3-processing,canon-cr3-core,canon-cr3-imageio \
  -am \
  -Djava.awt.headless=true
mvn -B --no-transfer-progress verify -pl canon-cr3-maven-smoke -Djava.awt.headless=true
```

Run the focused or full CR3 research suite from a checkout.

```bash
bash scripts/verify-cr3-research.sh --focused
bash scripts/verify-cr3-research.sh --full
```

## Workflow responsibilities

| Workflow | Pull requests | Main, scheduled and manual runs |
|---|---|---|
| [CI](../../.github/workflows/ci.yml) | Path classification, Java verification, frontend tests/lint/build and packaged browser smoke | Classifies pushes to main. Scheduled and manual runs also generate the Maven site, aggregate CPD report and badges. |
| [CR3 Packaged Consumer](../../.github/workflows/cr3-modules.yml) | Packaged CR3 artifacts, installed-POM dependencies, isolated Java 21 consumer and Maven Central preflight on relevant changes | Same checks on relevant pushes to main or manual runs. |
| [CR3 Benchmark History](../../.github/workflows/cr3-benchmark.yml) | Base/head JMH sentinel comparison on the same runner for relevant changes | Full JMH history on relevant pushes to main, weekly schedule and ordinary manual runs. |
| [CR3 Research Integration](../../.github/workflows/cr3-research.yml) | Focused evidence profile for changes to the CR3 implementation, fixtures and evidence inputs | Full reference-backed profile on scheduled and manual runs. |
| [CR3 Clean-room Evidence](../../.github/workflows/cleanroom-evidence.yml) | Validates the source register and retained reports, then builds a deterministic evidence archive on relevant changes | Same checks on relevant pushes to main or manual runs. |
| [CR3 Fiji distribution](../../.github/workflows/cr3-fiji-distribution.yml) | Tests the importer and installation archives when the Fiji module or distribution inputs change | A live release attaches the verified ZIPs and updates the hosted site. Manual dispatch can verify a build or republish the archive of an existing stable tag. |
| [Release Workflow](../../.github/workflows/deploy-release.yml) | Merging a same-repository PR labelled `release: publish` into `main` starts a release. The next development version returns to `main` through a PR. | Maintainers can also start a release manually on `main` or preview it with `dry_run`. |
| [Dependency review](../../.github/workflows/dependency-review.yml) | Rejects newly introduced vulnerable dependencies at the configured severity threshold. | Dependabot alerts and update PRs maintain the existing dependency baseline. |
| [CodeQL](../../.github/workflows/codeql.yml) | Analyzes Java, JavaScript/TypeScript, Python, C/C++ and workflow code, including fork PRs. | Repeats analysis on pushes to `main` and a weekly schedule. |

For Markdown-only changes under `docs/` and to the root `README.md`, CI validates documentation links and ownership in the path classification job. It skips the Maven, frontend and Docker smoke jobs. The CR3 reference manifest is a build input. The other workflows apply their own path filters.

The stable `Required checks` job always evaluates path classification, Maven
verification, frontend validation and packaged browser smoke. It accepts the
three product-job skips only after successful documentation-only classification.
A failed or cancelled prerequisite makes this final check fail. Scheduled and
manual runs require the product jobs even though they do not use path
classification. Keep this check required in the `main` ruleset.

CodeQL excludes only the three archived copies of `Cr3ImportProbe.java` under
`docs/cr3`; the canonical source and module tests remain in the scan. Its
`java-kotlin` category uses `build-mode: none`, which analyzes Java only; the
repository has no tracked Kotlin sources. The weekly run, scheduled for Wednesday
at 04:20 UTC, refreshes security analysis for analyzer and query updates even when
source files have not changed. It schedules five parallel language jobs, each
with a 45-minute timeout. Existing Maven verification and repository checks do
not perform these scans and cannot replace the scheduled analysis.

Workflow and dependency checks use read-only repository access on pull requests.
Report and benchmark generation also run without repository write permission;
separate publication jobs accept trusted `main` runs.

Product CI owns the production unit and integration suite. The packaged-consumer workflow checks the Git-backed Maven repository and the signed Central bundle at the candidate version derived from the root Maven `revision`. It then stages the runtime artifacts with `-DskipTests` and tests their use in an independent Maven project on Java 21.

The report job runs the [source-only CPD command](testing.md#duplicate-code-report-cpd)
once for the full Java reactor and uploads its HTML assets, raw XML, badge and
revision summary as `duplicate-code-report`. Successful reporting runs on `main`
publish it to the `duplication/` directory on GitHub Pages after Java verification
passes. Other Pages content, including benchmark history and the Fiji update site,
is preserved. The job explicitly requests a Pages build after publication because
commits made with `GITHUB_TOKEN` do not trigger that build automatically.
Duplicate groups are a metric for review, not an additional build
failure threshold; report-generation errors still fail the job.

## Publish a release

Merge a same-repository pull request labelled `release: publish` into `main`, or open **Actions → Release Workflow → Run workflow**, select `main` and run with the defaults. You can also start it from the CLI.

```bash
gh workflow run deploy-release.yml --ref main
```

Both version fields can be left blank. For example, starting at `0.1.6-SNAPSHOT` produces tag `v0.1.6` and next development version `0.1.7-SNAPSHOT`. On manual runs, set `release_version` to override the stable version or `development_version` to override the next snapshot. Select `dry_run` to build and verify the candidate locally on the runner.

The Maven Release Plugin's `release:prepare` goal versions the reactor, including the benchmark modules. Its `release:perform` goal checks out the stable tag and stages the six CR3 libraries. A live run stages the application JAR in a draft GitHub release. The trusted Fiji publication job verifies the JAR and both installation archives before publishing that draft once. A published release is only verified on retries; its assets are not replaced or added. The workflow also publishes the image to GHCR, the Fiji update site to Pages and the libraries to the Git-backed Maven repository and Maven Central. [Maven publication and verification](../cr3-maven-central.md) · [Fiji release verification](../cr3/fiji-update-site.md)

Publishing jobs use the `release` environment, restricted to `main` and `v*`
tags. The `v*` restriction matches tag names and assumes that only trusted
repository actors create those tags. Separate tag rules must permit creation
while rejecting updates and deletion; workflow guards also validate the caller
and publication source. There is no additional manual environment approval.
Protected `main` continues to receive version changes through pull requests; the
release process does not need a branch-protection bypass. Enable immutable GitHub
releases only with this draft-first publication flow installed.

The workflow opens one PR to bring the next development snapshot back to `main`. If repository settings block automatic PR creation, open the comparison link in the snapshot job and create the PR from the prepared branch. Select **Approve workflows to run** if prompted, and merge after the required checks and reviews pass. You can rerun failed jobs from the original release run. [GitHub Actions settings](https://docs.github.com/en/repositories/managing-your-repositorys-settings-and-features/enabling-features-for-your-repository/managing-github-actions-settings-for-a-repository#preventing-github-actions-from-creating-or-approving-pull-requests)

## Actions runner usage

Photographer is a public repository. Standard GitHub-hosted runner time is free for its public workflows. Larger runners have separate billing rules. [GitHub Actions billing](https://docs.github.com/en/billing/concepts/product-billing/github-actions)

The project limits duplicate work and bounds CI runtime.

- superseded runs are cancelled with workflow concurrency groups;
- the reference manifest check shares the Java runner;
- the Maven site and badge publication run on scheduled and manual invocations;
- the full reactor schedule is weekly rather than daily;
- CR3 production tests are not repeated by the packaged-consumer workflow;
- research uses the focused profile on relevant pull requests;
- benchmark pull requests use the sentinel suite;
- every job has a timeout;
- transient artifacts use short retention periods.

## Jobs fail before step 1

A workflow failure with all of the following characteristics is not a Maven, npm or
test failure:

- the job is created and immediately marked failed;
- no runner is assigned;
- the API reports `steps: null`;
- no job log blob exists;
- unrelated Java, frontend and Python jobs fail identically.

Check the run annotations, the job's `runs-on` label and GitHub Status before investigating project code. If GitHub reports an account or billing restriction, check which repository and runner type the notice names. Resume the affected jobs after resolving the reported cause.

## Change policy

- Do not move test assertions into workflow YAML.
- Do not weaken Maven or external-consumer verification to save minutes.
- Prefer eliminating duplicate execution, narrowing triggers and shortening artifact
  retention.
- Any new scheduled workflow must document expected runtime, frequency and why it
  cannot be covered by an existing job.
