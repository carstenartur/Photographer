#!/usr/bin/env python3
"""Run the pinned CodeQL bundle locally and in CI, then check its SARIF results."""

import argparse
import hashlib
import json
import math
from pathlib import Path
import platform
import shutil
import subprocess
import sys
import tarfile
import tempfile
import urllib.request

from verify_codeql_cache_policy import verify_cache_policy


VERSION = "2.27.6"
# Full release bundles include both the CLI and the corresponding query packs.
# https://github.com/github/codeql-action/releases/tag/codeql-bundle-v2.27.6
BUNDLE_SHA256 = {
    "linux64": "89824352b54c92eaff54dfcd27cfada6cb579a4c09d6668eba01a32d5a63745d",
    "linux-arm64": "b582b902bf31528a2dcb35b6dbdad58287cefb0f02f33dcc0ccdfd1b3f80a581",
    "osx64": "991a83be952f0276c1901bc27b40f4898a2d44a91ab752607aa0ce7c5c17e27a",
}
LANGUAGES = ("java-kotlin", "javascript-typescript", "python", "c-cpp", "actions")
QUERY_PACKS = {"codeql/java-queries": "1.12.2", "codeql/javascript-queries": "2.5.2",
               "codeql/python-queries": "1.9.2", "codeql/cpp-queries": "1.10.2",
               "codeql/actions-queries": "0.6.41"}


def bundle_platform():
    system, machine = platform.system(), platform.machine().lower()
    if system == "Linux" and machine in ("x86_64", "amd64"):
        return "linux64"
    if system == "Linux" and machine in ("aarch64", "arm64"):
        return "linux-arm64"
    if system == "Darwin" and machine in ("x86_64", "arm64"):
        return "osx64"
    raise ValueError(f"CodeQL profile supports Linux and macOS; unsupported host: {system} {machine}")


def install_bundle(archive, destination, expected_digest):
    with archive.open("rb") as stream:
        digest = hashlib.file_digest(stream, "sha256").hexdigest()
    if digest != expected_digest:
        raise ValueError(f"CodeQL bundle SHA-256 mismatch: expected {expected_digest}, got {digest}")
    destination.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="extract-", dir=destination.parent) as temporary:
        unpacked = Path(temporary) / "bundle"
        unpacked.mkdir()
        with tarfile.open(archive, "r:gz") as bundle:
            bundle.extractall(unpacked, filter="data")
        if not (unpacked / "codeql" / "codeql").is_file():
            raise ValueError("Verified archive does not contain the CodeQL executable")
        (unpacked / ".verified-sha256").write_text(expected_digest + "\n")
        unpacked.rename(destination)


def ensure_toolchain(cache_directory):
    host = bundle_platform()
    destination = cache_directory / VERSION / host
    expected_digest = BUNDLE_SHA256[host]
    if not destination.exists():
        destination.parent.mkdir(parents=True, exist_ok=True)
        url = (f"https://github.com/github/codeql-action/releases/download/codeql-bundle-v{VERSION}/"
               f"codeql-bundle-{host}.tar.gz")
        print(f"Downloading CodeQL {VERSION} ({host}); SHA-256 will be verified.", flush=True)
        with tempfile.TemporaryDirectory(prefix="download-", dir=destination.parent) as temporary:
            archive = Path(temporary) / "bundle.tar.gz"
            with urllib.request.urlopen(url, timeout=60) as response, archive.open("wb") as target:
                shutil.copyfileobj(response, target, length=1024 * 1024)
            install_bundle(archive, destination, expected_digest)
    marker = destination / ".verified-sha256"
    if not marker.is_file() or marker.read_text().strip() != expected_digest:
        raise ValueError(f"Unverified CodeQL cache. Remove {destination} and retry.")
    executable = destination / "codeql" / "codeql"
    actual = subprocess.run([str(executable), "version", "--format=terse"],
                            check=True, capture_output=True, text=True).stdout.strip()
    if actual != VERSION:
        raise ValueError(f"Expected CodeQL {VERSION}, found {actual!r}; remove {destination} and retry.")
    return executable


def validate_packs(document, bundle):
    """Reject local pack overrides rather than silently analyzing different queries."""
    found = {}
    for step in document.get("steps", []):
        if step.get("type") == "by-name-and-version" and step.get("found"):
            raise ValueError("CodeQL resolved additional downloaded packs outside the verified bundle")
        for scan in step.get("scans", []):
            if scan.get("ambiguous"):
                raise ValueError("CodeQL pack resolution is ambiguous")
            for name, pack in scan.get("found", {}).items():
                if not Path(pack["path"]).resolve().is_relative_to(bundle.resolve()):
                    raise ValueError(f"CodeQL resolved {name} outside the verified bundle")
                found.setdefault(name, pack["version"])
    for name, version in QUERY_PACKS.items():
        if found.get(name) != version:
            raise ValueError(f"Expected bundled {name}@{version}, found {found.get(name)!r}")


def result_rule(run, result):
    reference = result.get("rule", {})
    component = run["tool"]["driver"]
    component_index = reference.get("toolComponent", {}).get("index")
    if component_index is not None:
        component = run["tool"]["extensions"][component_index]
    rules = component.get("rules", [])
    rule_id = result.get("ruleId", reference.get("id"))
    index = reference.get("index", result.get("ruleIndex"))
    if index is not None:
        if not isinstance(index, int) or index < 0 or index >= len(rules):
            raise ValueError("SARIF refers to an unknown rule index")
        rule = rules[index]
        if rule_id and rule.get("id") != rule_id:
            raise ValueError("SARIF rule ID and index disagree")
        return rule
    return next((rule for rule in rules if rule.get("id") == rule_id), {})


def blocking_findings(document):
    """High/critical security findings and ordinary errors block local verification.

    This checks the whole checkout, including existing findings. Server-side PR
    diff baselines and dismissed alerts are deliberately not used.
    """
    runs = document.get("runs")
    if document.get("version") != "2.1.0" or not isinstance(runs, list) or not runs:
        raise ValueError("Expected a nonempty SARIF 2.1.0 report")
    failures = []
    for run in runs:
        if any(item.get("executionSuccessful") is False for item in run.get("invocations", [])):
            raise ValueError("CodeQL reported an unsuccessful SARIF invocation")
        for result in run.get("results", []):
            if any(item.get("status") == "accepted" for item in result.get("suppressions", [])):
                continue
            rule = result_rule(run, result)
            level = result.get("level", rule.get("defaultConfiguration", {}).get("level", "warning"))
            raw_score = rule.get("properties", {}).get("security-severity")
            score = float(raw_score) if raw_score is not None else 0.0
            if not math.isfinite(score) or not 0 <= score <= 10:
                raise ValueError(f"Invalid security severity: {raw_score!r}")
            blocking = score >= 7 if score > 0 else level == "error"
            if blocking:
                rule_id = rule.get("id", result.get("ruleId", "unknown rule"))
                message = result.get("message", {}).get("text", "")
                failures.append(f"{rule_id}: {message}")
    return failures


def analyze_checkout(executable, source, output, work_directory, languages, *, threads, ram):
    if work_directory.resolve().is_relative_to(source.resolve()):
        raise ValueError("CodeQL databases and caches must be outside the checkout")
    work_directory.mkdir(parents=True, exist_ok=True)
    output.mkdir(parents=True, exist_ok=True)
    common = [f"--threads={threads}", f"--ram={ram}",
              f"--common-caches={work_directory / 'common'}",
              f"--search-path={executable.parent}"]
    failures = []
    for language in languages:
        sarif = output / f"{language}.sarif"
        sarif.unlink(missing_ok=True)
        print(f"Analyzing {language} with CodeQL {VERSION}...", flush=True)
        try:
            with tempfile.TemporaryDirectory(prefix="analysis-", dir=work_directory) as temporary:
                database = Path(temporary) / language
                subprocess.run([
                    str(executable), "database", "create", str(database),
                    f"--language={language}", "--build-mode=none", f"--source-root={source}",
                    f"--codescanning-config={source / '.github/codeql/codeql-config.yml'}", *common,
                ], cwd=source, check=True)
                queries = ([str(source / ".github/codeql/actions/actions-code-scanning.qls")]
                           if language == "actions" else [])
                subprocess.run([
                    str(executable), "database", "analyze", str(database), *queries,
                    "--format=sarifv2.1.0", f"--output={sarif}",
                    f"--sarif-category=/language:{language}", "--sarif-include-query-help=always",
                    "--no-download", *common,
                ], cwd=source, check=True)
                findings = blocking_findings(json.loads(sarif.read_text()))
                failures.extend(f"{language}: {finding}" for finding in findings)
                print(f"{language}: {len(findings)} blocking finding(s); report: {sarif}", flush=True)
        except (OSError, ValueError, KeyError, IndexError, subprocess.CalledProcessError) as error:
            sarif.unlink(missing_ok=True)
            failures.append(f"{language}: analysis failed: {error}")
    return failures


def positive_integer(value):
    number = int(value)
    if number <= 0:
        raise argparse.ArgumentTypeError("must be a positive integer")
    return number


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source-root", type=Path, default=Path(__file__).resolve().parent.parent)
    parser.add_argument("--output-dir", type=Path)
    parser.add_argument("--cache-dir", type=Path, default=Path.home() / ".cache/photographer/codeql")
    parser.add_argument("--languages", default=",".join(LANGUAGES))
    parser.add_argument("--threads", type=positive_integer, default=2)
    parser.add_argument("--ram", type=positive_integer, default=4096, help="Memory budget in MB")
    args = parser.parse_args(argv)
    languages = list(dict.fromkeys(item.strip() for item in args.languages.split(",")))
    if any(language not in LANGUAGES for language in languages):
        parser.error(f"Unsupported CodeQL language; choose a comma-separated subset of {','.join(LANGUAGES)}")
    try:
        source = args.source_root.resolve()
        output = (args.output_dir or source / "target/codeql").resolve()
        cache = args.cache_dir.expanduser().resolve()
        if cache.is_relative_to(source):
            raise ValueError("The CodeQL tool cache must be outside the checkout")
        if not (source / ".github/codeql/codeql-config.yml").is_file():
            raise ValueError(f"Missing CodeQL configuration under {source}")
        output.mkdir(parents=True, exist_ok=True)
        for language in languages:
            (output / f"{language}.sarif").unlink(missing_ok=True)
        executable = ensure_toolchain(cache)
        work = cache / VERSION / "work"
        work.mkdir(parents=True, exist_ok=True)
        packs = subprocess.run([
            str(executable), "resolve", "packs", "--format=json",
            f"--common-caches={work / 'common'}", f"--search-path={executable.parent}",
        ], cwd=source, check=True, capture_output=True, text=True)
        validate_packs(json.loads(packs.stdout), executable.parent)
        if "actions" in languages:
            verify_cache_policy(executable, source, work, threads=args.threads, ram=args.ram)
        failures = analyze_checkout(executable, source, output, work, languages,
                                    threads=args.threads, ram=args.ram)
        if failures:
            for failure in failures:
                print(f"CodeQL verification failed: {failure}", file=sys.stderr)
            return 1
    except (OSError, ValueError, KeyError, tarfile.TarError, subprocess.CalledProcessError) as error:
        print(f"CodeQL verification failed: {error}", file=sys.stderr)
        return 1
    print("CodeQL verification passed for all selected languages.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
