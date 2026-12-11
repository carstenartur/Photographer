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
The Docker browser-smoke job uses Ubuntu 24.04 with the pinned Playwright version,
so `ubuntu-latest` runner migrations do not change its browser system dependencies.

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

## Maven dependency caching

CI restores Maven's local repository through the shared
[Maven cache action](../../.github/actions/maven-cache/action.yml). Its key includes
the runner OS and architecture, the build family and all reactor POMs, Maven
extensions and wrapper configuration. Each build family saves its completed cache
after a successful job, so a short consumer build cannot occupy the product
build's cache key with an incomplete dependency set.

When a dependency update changes that key, the action first restores the latest
cache for the same build family, then tries another Maven build family and the
previous `setup-java` cache format. Existing artifacts remain available; Maven
downloads only the additional versions or metadata it needs. This differs from
`setup-java`'s exact-key-only Maven restore. GitHub's normal branch isolation still
applies: pull requests can read the default branch's cache, while their saved
caches cannot replace caches used by `main`.

Fiji distribution uses the same keys in a direct restore-only step, allowing it
to build historical source tags that predate the local cache action.

Docker builds use the same artifact cache under the `docker-v2` scope. The project's
[Docker Maven cache script](../../scripts/docker_maven_cache.py) loads it into the
`photographer-maven` cache mount before the build and exports new downloads before
the cache action saves it. It uses the Maven image already declared in the
Dockerfile and requires no additional third-party GitHub Action.
Both Maven build steps share that locked mount, preserving dependencies across
POM changes and fresh CI builders. The separate Docker layer cache can also skip
unchanged build steps; local Docker builds retain the mount on their own builder.

The same transfer is available from a checkout:

```bash
python3 scripts/docker_maven_cache.py restore --repository "$HOME/.m2/repository"
docker buildx build --load -t photographer:local .
python3 scripts/docker_maven_cache.py save --repository "$HOME/.m2/repository"
```

When using a named builder, pass the same `--builder` value to all three commands.
The restore and export targets receive a fresh build argument on each invocation,
because changes inside a mutable cache mount do not invalidate Docker's layer
cache. Do not use `--no-cache` for these transfers: BuildKit also prunes referenced
cache mounts, leaving nothing to export. Export adds downloaded artifacts to the
host repository without deleting unrelated existing dependencies. An empty export
fails the transfer instead of silently reporting a successful cache save.

## CodeQL from a checkout

Run the actual CodeQL analysis for all five configured languages through Maven:

```bash
mvn -B --no-transfer-progress -N -P codeql verify
```

The `-N` option runs the root profile without building the Java reactor. Maven
invokes the repository's [CodeQL runner](../../scripts/run_codeql.py), which
extracts and analyzes Java, JavaScript/TypeScript, Python, C/C++ and GitHub Actions
code. The CI matrix invokes that same profile once per language. To reproduce a
single matrix job, use its language identifier:

```bash
mvn -B --no-transfer-progress -N -P codeql verify -Dcodeql.languages=java-kotlin
```

The other identifiers are `javascript-typescript`, `python`, `c-cpp` and `actions`.
The runner uses two threads and a 4096 MB CodeQL memory budget by default; override
them with `-Dcodeql.threads` and `-Dcodeql.ram` when needed.

The product build runs repository utility tests through the Maven
`repository-checks` profile, so its cache includes the `exec-maven-plugin` and
dependencies also needed by the CodeQL profile. CodeQL restores this cache using
the `product-v2` scope and the same fallback keys. Its five language jobs have
read-only cache access and do not publish partial caches under the shared key.
On a cache miss, Maven still resolves dependencies normally. CI wraps the same
Maven command with the repository's bounded retry helper for transient transfer
errors such as HTTP 429 or 503. To reproduce that invocation locally:

```bash
python3 scripts/run_maven_with_retry.py -B --no-transfer-progress -N -P codeql verify -Dcodeql.languages=java-kotlin
```

The helper makes at most three attempts, with a 45-second pause before each retry.
Compilation errors, test failures, security findings and missing artifact versions
remain failures; they are not retried.

Use the normal project Maven/JDK installation and Python 3.12 or newer. The
supported tool bundles cover
glibc-based Linux on x64/ARM64 and macOS; Apple's ARM-based machines also need
Rosetta 2. The first run downloads the official CodeQL 2.27.6 bundle, verifies its
pinned SHA-256 checksum and reuses it on later runs. The bundle includes the query
packs, so neither the analyzer nor the queries silently follow a `latest` version.
Allow several GB for the toolchain and temporary databases. Tool files and working
databases stay outside the scanned checkout; final SARIF reports are written to
`target/codeql/<language>.sarif`. A GitHub account or token is not required for
local analysis of this public repository. The first download and Java dependency
resolution can need internet access.

The default tool cache is `~/.cache/photographer/codeql`. Use
`-Dcodeql.cacheDirectory=/absolute/path/outside/the/checkout` to place the cache
and temporary databases on a different disk.

Extraction and query failures fail the Maven command. The local gate also fails
for high or critical security findings (security severity at least 7.0) and
ordinary error findings. Security severity takes precedence over an ordinary
SARIF level. The gate evaluates every unsuppressed finding in the checkout and
honors accepted suppressions recorded in SARIF. GitHub's PR check also uses the
changed lines, its baseline and alert state, so its displayed status can differ.
GitHub-specific result upload and presentation follow the Maven step
in CI, including when findings make that step fail.

Both execution paths use the same [source configuration](../../.github/codeql/codeql-config.yml).
It excludes only three archived copies of `Cr3ImportProbe.java` under `docs/cr3`;
the canonical source and module tests remain in scope. The `java-kotlin` category
uses `build-mode: none`, which analyzes Java only; there are no tracked Kotlin
sources. This scan does not replace compilation or the product test suite.

The Actions suite has one repository-owned compatibility correction for
`actions/cache-poisoning/poisonable-step`. The pinned upstream query assumes that
every applicable default-branch job can write caches; it does not understand
GitHub's job-level `cache-mode`. The replacement keeps the same rule ID and logic
but recognizes literal `cache-mode: read` and `cache-mode: none` as prohibiting
cache writes. Other modes, expressions and missing declarations keep the original
behavior. All other default Actions queries remain in the suite. This prevents
false positives for the Fiji job's existing read-only cache policy without
removing that job or a security rule from analysis. See GitHub's
[cache access rules](https://docs.github.com/en/actions/reference/workflows-and-actions/workflow-syntax#jobsjob_idcache-mode).
Every Maven Actions scan first checks this query against five generated workflows
outside the checkout. It must accept the literal read-only modes and still report
write access, missing configuration and expression-valued configuration.

When updating CodeQL, update the pinned bundle version and checksums together,
verify the included query-pack versions, recheck the compatibility correction
against the upstream rule and rerun this Maven profile. The weekly
run on Wednesday at 04:20 UTC repeats the committed configuration. It does not
upgrade the pinned analyzer automatically. CI schedules five parallel language
jobs, each with a 45-minute timeout.

See GitHub's [CLI setup guidance](https://docs.github.com/en/code-security/codeql-cli/getting-started-with-the-codeql-cli/setting-up-the-codeql-cli),
[database creation reference](https://docs.github.com/en/code-security/reference/code-scanning/codeql/codeql-cli-manual/database-create)
and [analysis reference](https://docs.github.com/en/code-security/reference/code-scanning/codeql/codeql-cli-manual/database-analyze)
for the underlying tool and extraction modes.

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

The `codeql` Maven profile performs the source analysis described above. The
`repository-checks` profile tests repository helpers, including the CodeQL runner;
it does not execute CodeQL itself.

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
