# CR3 Maven releases

A regular Photographer release publishes six CR3 libraries to the project's `maven-repository` Git branch and to Maven Central. The public Git branch supports anonymous HTTPS downloads. Central serves the published coordinates to Maven consumers. [Start a release](developer/ci.md#publish-a-release)

## Resolve a released version

For Java 21 or newer, add `io.github.carstenartur:cr3-imageio:0.1.8` to your application's dependencies. Maven Central supplies this artifact and its five CR3 dependencies. The dependency snippets below also show direct access to the container parser. [Consumer examples](#consumer-examples) · [Photographer 0.1.8](releases/0.1.8.md)

## Git-backed repository

Run from the Photographer checkout with JDK 25, Maven 3.9.x, Git and Python 3. The first command performs the Maven file deployment alone. The second performs a fresh deployment, validates every payload, checksums and flattened POM, and resolves `cr3-imageio` and its five sibling libraries using an isolated Maven consumer repository.

```bash
mvn -B -ntp -f release/canon-cr3-public/pom.xml -Ppublic-repository-release \
  -Drevision=0.1.5 clean deploy
python3 scripts/cr3_repository.py 0.1.5
```

The automated consumers and Central preflight reuse third-party plugins and
dependencies from `~/.m2/repository`. Both Photographer groups,
`io.github.carstenartur` and `com.photographer.focusstack` (including subgroups),
are excluded from the copy. The staged consumer must still download every
candidate POM and JAR from the staged repository and match its bytes. Existing
Maven origin metadata
is copied unchanged; failed-download markers, partial files and symlinks are
excluded. After successful verification, third-party downloads are copied back
so that subsequent consumers can reuse them. The temporary candidate repository
is then deleted.

If Maven uses a different local repository through settings or `-Dmaven.repo.local`,
select that same path explicitly for these helpers:

```bash
PHOTOGRAPHER_MAVEN_DEPENDENCY_CACHE=/path/to/maven-repository \
  python3 scripts/cr3_repository.py 0.1.5
```

The same environment variable applies to `run_cr3_central_preflight.sh` and
`verify_central_release.py`. The dependency copy needs no Maven invocation or
network access.

Both commands produce `target/public-maven-repository/`. Ordinary dependency downloads use Maven's configured repositories. Neither command publishes remotely or needs a Central token or signing key. Select one publisher profile per build.

The **Release Workflow** stages the six libraries at the stable tag and fast-forwards `maven-repository`. Each version's POM, binary, sources, Javadoc and checksums are immutable. An identical prior Maven release can be reused. A changed or partial version directory stops publication. GitHub Release remains the archival event for a configured Zenodo integration. Record an archive DOI only after the record exists.

<a id="resolve-a-version-from-the-private-git-branch"></a>

### Resolve a version from the public Git branch

From the Photographer checkout, point Maven at the public `maven-repository` branch and select an exact release. This example resolves the archived `0.1.5` artifacts over HTTPS using an empty local Maven cache.

```bash
mvn -B -f release/canon-cr3-consumer/pom.xml -Pphotographer-releases \
  -Dphotographer.repository.url=https://raw.githubusercontent.com/carstenartur/Photographer/maven-repository/ \
  "-Dmaven.repo.local=$(mktemp -d)" \
  -Dcr3.version=0.1.5 \
  org.apache.maven.plugins:maven-dependency-plugin:3.11.0:copy-dependencies
```

The command copies the six CR3 runtime JARs and their external dependencies to `release/canon-cr3-consumer/target/dependency/`. To use the same repository in another application, copy the `photographer-releases` profile from the [standalone consumer POM](../release/canon-cr3-consumer/pom.xml) or add its repository entry under `<project><repositories>`.

For a locally staged candidate, use `"-Dphotographer.repository.url=file://$PWD/target/public-maven-repository"`. For a release published to Maven Central, omit both `-Pphotographer-releases` and `-Dphotographer.repository.url`.

## Public coordinates

The public group is:

```text
io.github.carstenartur
```

The **CR3 ImageIO** library provides Java ImageIO readers and writers for Canon CR3 and uncompressed Bayer DNG. The [ImageIO guide](cr3/imageio.md) describes the supported layouts and write profiles.

The six artifacts below share version `0.1.8` on Maven Central. In this version `ImageIO.read(File)` develops the full-resolution RAW by default. The Git-backed example above selects the archived `0.1.5` release. [ImageIO migration note](cr3/imageio.md)

| Artifact | Purpose |
|---|---|
| `cr3-container` | ISO BMFF / CR3 box parsing and payload access |
| `cr3-metadata` | EXIF, MakerNote, CTMD and sensor metadata |
| `cr3-codec` | experimental CRX RAW decoding and linear Bayer model |
| `cr3-processing` | crop, pedestal, demosaic, white-balance and color processing |
| `cr3-core` | decoder facade and camera-profile lossless CR3 writer |
| `cr3-imageio` | `javax.imageio` readers, writers and service-provider integration |

The binary and sources JARs carry the project's MIT notice at `META-INF/cr3/LICENSE`. The ImageIO JAR also contains `META-INF/cr3/imageio.md` and `META-INF/cr3/import.md`. The core JAR contains the import guide. In the respective Javadoc JARs, these files are at the archive root.

The following repository modules are intentionally excluded from the public runtime bundle:

- `canon-cr3-reference-testkit`;
- `canon-cr3-research`;
- `canon-cr3-maven-smoke`;
- `canon-cr3-benchmark`;
- `canon-cr3-cli`;
- the internal monoreactor parent and the release aggregator.

The external Maven smoke test verifies that the runtime dependency graph contains exactly the six public libraries and none of the excluded modules.

## Published POM model

The source modules continue to inherit the repository's internal Spring Boot parent for normal development. Both release profiles use `flatten-maven-plugin` in `oss` mode so the deployed consumer POMs:

- have no parent dependency on the monoreactor;
- contain explicit runtime dependency versions;
- preserve required project, license, developer, SCM and issue metadata;
- contain no test, research or SNAPSHOT dependency.

The dedicated release reactor selects the six libraries. The container test fixtures are installed locally for sibling test suites. Only the runtime JAR, sources JAR, Javadoc JAR and flattened POM for each module go into the Sonatype bundle.

## Optional Central bundle preflight

From the repository root, use JDK 25 and Maven 3.9.x. This command generates a temporary GnuPG key, builds the candidate in an isolated Maven repository and checks the **exact ZIP produced by Sonatype**. It needs Python 3, GnuPG and access to download the Maven build dependencies.

```bash
bash scripts/run_cr3_central_preflight.sh
```

The script derives the candidate version from the root POM's Maven `revision`. Pass a stable version such as `0.1.7` explicitly to preflight that version. The script verifies 24 payloads, their 96 checksums and their 24 detached signatures. It writes `target/cr3-central-preflight/central-bundle.zip`, its SHA-256 digest and the build log, then deletes the temporary keyring and repository. The CR3 Packaged Consumer workflow runs the same preflight for the checked-out candidate version.

With your own signing key, build the bundle directly from Maven. Selecting `central-release` defaults to local bundling. Run Maven in its normal network mode. With `-o`, Maven skips Sonatype’s bundle goal even after all dependencies are cached.

```bash
mvn -B -ntp -f release/canon-cr3-public/pom.xml -Pcentral-release \
  -Drevision=0.1.5 clean deploy
```

Maven logs the bundle path. The default output location in this reactor is `canon-cr3-container/target/central-publishing/central-bundle.zip`. Build inputs use a fixed archive timestamp. Signing times and one-use keys naturally change the detached signatures.

The preflight signs with a disposable key. Use the release key for a Portal deployment. Check the ZIP byte count and the organization's [Central publishing usage](https://central.sonatype.org/publish/maven-central-publishing-limits/) before submitting a release. The bundle includes only the six CR3 libraries and their publication files.

## Release credentials

Use a Central Portal user token authorized for `io.github.carstenartur`. Put the token in your secret store and reference its two environment variables in the `servers` section of Maven settings (usually `~/.m2/settings.xml`).

```xml
<server>
  <id>central</id>
  <username>${env.CENTRAL_USERNAME}</username>
  <password>${env.CENTRAL_PASSWORD}</password>
</server>
```

Local signing uses your GnuPG keyring. Select a key with `-Dgpg.keyname=FULL_FINGERPRINT` when needed. For an ASCII-armored private key in `MAVEN_GPG_KEY`, pass `-Dgpg.signer=bc`. The Maven GPG plugin reads `MAVEN_GPG_PASSPHRASE` for encrypted keys and supports the optional `MAVEN_GPG_KEY_FINGERPRINT`. Publish the corresponding public key through a Central-supported keyserver.

## Central Portal publication

Run from the tagged release checkout with a stable version already set in its POM. Maven signs the same set of artifacts and the official extension assembles the bundle as in preflight. Choose one operation.

| Operation | Maven command |
|---|---|
| Upload, wait for validation, then publish this deployment in the Portal | `mvn -B -ntp -f release/canon-cr3-public/pom.xml -Pcentral-release -Dcentral.skipUpload=false clean deploy` |
| Upload, publish automatically and wait for confirmation | `mvn -B -ntp -f release/canon-cr3-public/pom.xml -Pcentral-release -Dcentral.skipUpload=false -Dcentral.autoPublish=true -Dcentral.waitUntil=published clean deploy` |

Record the deployment ID Maven prints. If a run is interrupted after upload, check the existing deployment before retrying. A published version is immutable.

The **Release Workflow** publishes to Central from its stable `vX.Y.Z` tag. To finish Central publication for an existing release with the current workflow, run **CR3 Maven Central** on `main`, set `existing_tag` to the published GitHub tag (for example `v0.1.7`), and choose `publish`. Running the workflow directly on a stable tag uses the workflow definition at that tag. It verifies the checkout and deploys the signed bundle without changing Git refs or opening a snapshot PR. Select `validate` to upload for approval or `publish` to publish automatically. For a previously validated upload, open the existing deployment in the Portal, check the six coordinates and publish it there.

Central publication runs in the GitHub Actions `release` environment. The caller passes the existing repository secrets by name. A same-named environment secret takes precedence. The credential names are `CENTRAL_USERNAME`, `CENTRAL_PASSWORD`, `MAVEN_GPG_KEY` and, for an encrypted key, `MAVEN_GPG_PASSPHRASE`. The optional `MAVEN_GPG_FINGERPRINT` maps to the GPG plugin’s fingerprint variable.

The release profile and credential names follow the project’s [jgit-storage-hibernate release procedure](https://github.com/carstenartur/jgit-storage-hibernate/blob/540b847706f9d03ac286a21fefd432787e122671/docs/maven-central.md). See also the [Sonatype plugin documentation](https://central.sonatype.org/publish/publish-portal-maven/).

### Verify the published Central version

From the Photographer checkout, resolve `0.1.8` using a fresh Maven cache and the default Central repository.

```bash
mvn -B -f release/canon-cr3-consumer/pom.xml \
  "-Dmaven.repo.local=$(mktemp -d)" -Dcr3.version=0.1.8 \
  org.apache.maven.plugins:maven-dependency-plugin:3.11.0:copy-dependencies
```

Check that the consumer resolved all six CR3 JARs at the same version. Record the deployment ID and the published version in the release record.

## Consumer examples

Use [the Java ImageIO examples](cr3/imageio.md) for reader registration, preview selection and sensor parameters. For imports with `Cr3Decoder` and original JPEG extraction, see [Import a CR3 file](cr3/import.md).

ImageIO integration:

```xml
<dependency>
  <groupId>io.github.carstenartur</groupId>
  <artifactId>cr3-imageio</artifactId>
  <version>0.1.8</version>
</dependency>
```

Low-level container access:

```xml
<dependency>
  <groupId>io.github.carstenartur</groupId>
  <artifactId>cr3-container</artifactId>
  <version>0.1.8</version>
</dependency>
```

The ImageIO dependency resolves the remaining supported runtime modules transitively. Applications do not need to declare research or test infrastructure.

## Verified 0.1.5 distribution

The 0.1.5 archives resolve from the authorized Git-backed repository checkout. An independent consumer started with an empty Maven cache and retrieved all six POMs, runtime JARs, sources and Javadocs. Java 21 discovered the CR3 ImageIO provider from those dependencies. [Pinned Maven tree](https://github.com/carstenartur/Photographer/tree/9af70e857d3f138b2688f377e135e85b850f0c81) · [Checksums and release channels](releases/0.1.5.md#artifact-verification)

[Verify 0.1.8 from Maven Central](#verify-the-published-central-version)
