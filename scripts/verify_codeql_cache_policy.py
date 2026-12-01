#!/usr/bin/env python3
"""Check the native Actions query against generated safe and unsafe workflows."""

import json
from pathlib import Path
import subprocess
import tempfile


RULE_ID = "actions/cache-poisoning/poisonable-step"
UNSAFE_CASES = {"write", "missing", "expression"}


def write_fixture(source):
    lines = [
        "name: Cache permission regression", "on:", "  workflow_dispatch:", "    inputs:",
        "      ref:", "        type: string", "        required: true", "      cache_mode:",
        "        type: string", "        default: read", "permissions:", "  contents: read", "jobs:",
    ]
    ranges = {}
    for case, mode in (("read", "read"), ("none", "none"), ("write", "write"),
                       ("missing", None), ("expression", "${{ inputs.cache_mode }}")):
        first_line = len(lines) + 1
        lines.extend([f"  {case}:", "    runs-on: ubuntu-latest"])
        if mode is not None:
            lines.append(f"    cache-mode: {mode}")
        lines.extend([
            "    steps:",
            "      - uses: actions/checkout@3d3c42e5aac5ba805825da76410c181273ba90b1",
            "        with:", "          ref: ${{ inputs.ref }}", "          persist-credentials: false",
            "      - run: npm install",
        ])
        ranges[case] = (first_line, len(lines))
    workflow = source / ".github/workflows/cache-policy.yml"
    workflow.parent.mkdir(parents=True)
    workflow.write_text("\n".join(lines) + "\n")
    return ranges


def check_fixture_results(document, ranges):
    if document.get("version") != "2.1.0" or not document.get("runs"):
        raise ValueError("Cache policy regression did not produce a SARIF 2.1.0 report")
    reported = set()
    for run in document["runs"]:
        if any(item.get("executionSuccessful") is False for item in run.get("invocations", [])):
            raise ValueError("Cache policy regression analysis was unsuccessful")
        for result in run.get("results", []):
            if result.get("ruleId") != RULE_ID:
                raise ValueError("Cache policy regression ran an unexpected query")
            for location in result.get("locations", []):
                physical = location["physicalLocation"]
                if physical["artifactLocation"]["uri"] != ".github/workflows/cache-policy.yml":
                    raise ValueError("Cache policy regression reported an unexpected source")
                line = physical["region"]["startLine"]
                matching = [case for case, (first, last) in ranges.items() if first <= line <= last]
                if len(matching) != 1:
                    raise ValueError("Cache policy regression reported an unknown fixture location")
                reported.add(matching[0])
    if reported != UNSAFE_CASES:
        raise ValueError(f"Cache policy regression expected {sorted(UNSAFE_CASES)}, got {sorted(reported)}")


def verify_cache_policy(executable, source, work_directory, *, threads, ram):
    """Run during Maven's Actions scan; no vulnerable workflow is stored in the checkout."""
    print("Verifying the Actions cache permission query against five generated cases...", flush=True)
    common = [f"--threads={threads}", f"--ram={ram}",
              f"--common-caches={work_directory / 'common'}", f"--search-path={executable.parent}"]
    with tempfile.TemporaryDirectory(prefix="cache-policy-", dir=work_directory) as temporary:
        root = Path(temporary)
        fixture = root / "source"
        ranges = write_fixture(fixture)
        database, report = root / "database", root / "results.sarif"
        subprocess.run([
            str(executable), "database", "create", str(database), "--language=actions",
            "--build-mode=none", f"--source-root={fixture}", *common,
        ], check=True)
        subprocess.run([
            str(executable), "database", "analyze", str(database),
            str(source / ".github/codeql/actions/CorrectedCachePoisoning.ql"),
            "--format=sarifv2.1.0", f"--output={report}", "--no-download", *common,
        ], check=True)
        check_fixture_results(json.loads(report.read_text()), ranges)
    print("Actions cache policy regression passed: read/none are safe; write/missing/expression are detected.",
          flush=True)
