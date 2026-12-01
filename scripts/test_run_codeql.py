#!/usr/bin/env python3
"""Exercise the Maven CodeQL runner's local security gate and tool boundary."""

import importlib.util
import hashlib
import io
import json
import os
from pathlib import Path
import subprocess
import sys
import tarfile
import tempfile
import unittest
from unittest.mock import patch


SCRIPT = Path(__file__).with_name("run_codeql.py")


def report(*, score=None, level=None, default_level="warning", suppression=None):
    rule = {"id": "py/example", "defaultConfiguration": {"level": default_level}}
    if score is not None:
        rule["properties"] = {"security-severity": score}
    result = {"ruleId": "py/example", "ruleIndex": 0,
              "message": {"text": "Unsafe input"}}
    if level is not None:
        result["level"] = level
    if suppression is not None:
        result["suppressions"] = [{"kind": "inSource", "status": suppression}]
    return {"version": "2.1.0", "runs": [{
        "tool": {"driver": {"name": "CodeQL", "rules": [rule]}},
        "results": [result],
        "invocations": [{"executionSuccessful": True}],
    }]}


class CodeqlTest(unittest.TestCase):
    def setUp(self):
        self.assertTrue(SCRIPT.is_file(), "The local CodeQL runner is not implemented")
        spec = importlib.util.spec_from_file_location("run_codeql", SCRIPT)
        self.runner = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(self.runner)

    def test_high_and_critical_security_findings_block(self):
        for score in ("7.0", "9.8", "10.0"):
            with self.subTest(score=score):
                failures = self.runner.blocking_findings(report(score=score))
                self.assertEqual(len(failures), 1)
                self.assertIn("py/example", failures[0])

    def test_security_score_takes_precedence_over_error_level(self):
        for score in ("0.1", "4.0", "6.9"):
            with self.subTest(score=score):
                self.assertEqual(self.runner.blocking_findings(report(score=score, level="error")), [])

    def test_non_security_error_uses_result_or_rule_default_level(self):
        self.assertEqual(len(self.runner.blocking_findings(report(level="error"))), 1)
        self.assertEqual(len(self.runner.blocking_findings(report(default_level="error"))), 1)
        self.assertEqual(self.runner.blocking_findings(report(default_level="error", level="warning")), [])
        self.assertEqual(len(self.runner.blocking_findings(report(score="0.0", level="error"))), 1)

    def test_only_accepted_sarif_suppressions_are_honored(self):
        self.assertEqual(self.runner.blocking_findings(report(score="9.0", suppression="accepted")), [])
        for status in ("underReview", "rejected"):
            with self.subTest(status=status):
                self.assertEqual(len(self.runner.blocking_findings(report(score="9.0", suppression=status))), 1)

    def test_failed_invocation_or_missing_runs_cannot_pass(self):
        failed = report()
        failed["runs"][0]["invocations"][0]["executionSuccessful"] = False
        for document in ({}, {"version": "2.1.0", "runs": []}, failed):
            with self.subTest(document=document):
                with self.assertRaises(ValueError):
                    self.runner.blocking_findings(document)

    def test_pack_grouped_rules_are_resolved(self):
        document = report(score="8.0")
        run = document["runs"][0]
        run["tool"]["extensions"] = [{"name": "codeql/python-queries",
                                      "rules": run["tool"]["driver"].pop("rules")}]
        result = run["results"][0]
        result.pop("ruleIndex")
        result["rule"] = {"id": "py/example", "index": 0, "toolComponent": {"index": 0}}
        self.assertEqual(len(self.runner.blocking_findings(document)), 1)

    def test_malformed_security_scores_fail_closed(self):
        for score in ("NaN", "infinity", "unknown", "-1", "11"):
            with self.subTest(score=score):
                with self.assertRaises(ValueError):
                    self.runner.blocking_findings(report(score=score))

    def write_bundle(self, directory, *, escape=False):
        archive = directory / "bundle.tar.gz"
        with tarfile.open(archive, "w:gz") as bundle:
            entry = tarfile.TarInfo("../outside" if escape else "codeql/codeql")
            data = b"#!/bin/sh\nexit 0\n"
            entry.size = len(data)
            entry.mode = 0o755
            bundle.addfile(entry, io.BytesIO(data))
        return archive, hashlib.sha256(archive.read_bytes()).hexdigest()

    def test_bundle_checksum_is_verified_before_extracting(self):
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary)
            archive, _ = self.write_bundle(directory)
            with self.assertRaisesRegex(ValueError, "SHA-256"):
                self.runner.install_bundle(archive, directory / "installed", "0" * 64)
            self.assertFalse((directory / "installed").exists())

    def test_bundle_extraction_rejects_path_escape(self):
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary)
            archive, digest = self.write_bundle(directory, escape=True)
            with self.assertRaises((ValueError, tarfile.FilterError)):
                self.runner.install_bundle(archive, directory / "installed", digest)
            self.assertFalse((directory / "outside").exists())
            self.assertFalse((directory / "installed" / ".verified-sha256").exists())

    def test_verified_bundle_is_installed_with_marker(self):
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary)
            archive, digest = self.write_bundle(directory)
            destination = directory / "installed"
            self.runner.install_bundle(archive, destination, digest)
            self.assertTrue((destination / "codeql" / "codeql").is_file())
            self.assertEqual((destination / ".verified-sha256").read_text().strip(), digest)

    def fake_codeql(self, directory):
        """Replace only the large external CLI; execute the runner and file IO."""
        command = directory / "codeql"
        command.write_text(f"#!{sys.executable}\n" + '''
import json
import os
from pathlib import Path
import sys
args = sys.argv[1:]
with open(os.environ["FAKE_CODEQL_LOG"], "a") as log:
    log.write(json.dumps(args) + "\\n")
database = Path(args[2])
if args[:2] == ["database", "create"]:
    if database.name == os.environ.get("FAKE_CODEQL_FAILURE"):
        sys.exit(32)
    database.mkdir()
elif args[:2] == ["database", "analyze"]:
    output = Path(next(arg.split("=", 1)[1] for arg in args if arg.startswith("--output=")))
    reports = json.loads(os.environ["FAKE_CODEQL_REPORTS"])
    output.write_text(json.dumps(reports[database.name]))
    if database.name == os.environ.get("FAKE_CODEQL_ANALYZE_FAILURE"):
        sys.exit(2)
else:
    sys.exit(2)
''')
        command.chmod(0o755)
        return command

    def test_analysis_failure_removes_stale_result_and_other_languages_still_run(self):
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary)
            source = directory / "checkout"
            source.mkdir()
            output = source / "target" / "codeql"
            output.mkdir(parents=True)
            (output / "python.sarif").write_text(json.dumps(report()))
            log = directory / "calls.jsonl"
            with patch.dict(os.environ, {"FAKE_CODEQL_LOG": str(log),
                                         "FAKE_CODEQL_FAILURE": "python",
                                         "FAKE_CODEQL_REPORTS": json.dumps({"actions": report(score="4.0")})}):
                failures = self.runner.analyze_checkout(
                    self.fake_codeql(directory), source, output, directory / "cache",
                    ["python", "actions"], threads=2, ram=4096,
                )
            self.assertEqual(len(failures), 1)
            self.assertIn("python", failures[0])
            self.assertFalse((output / "python.sarif").exists())
            self.assertTrue((output / "actions.sarif").is_file())
            calls = [json.loads(line) for line in log.read_text().splitlines()]
            self.assertEqual([call[:2] for call in calls], [
                ["database", "create"], ["database", "create"], ["database", "analyze"],
            ])
            self.assertIn("--language=actions", calls[1])
            self.assertIn("--build-mode=none", calls[1])
            self.assertIn(f"--source-root={source}", calls[1])
            self.assertIn(f"--codescanning-config={source / '.github/codeql/codeql-config.yml'}", calls[1])
            self.assertIn("--format=sarifv2.1.0", calls[2])
            self.assertIn("--no-download", calls[2])
            self.assertIn("--sarif-category=/language:actions", calls[2])
            for call in calls:
                self.assertFalse(Path(call[2]).is_relative_to(source))
                self.assertFalse(Path(call[2]).exists(), "Temporary databases should be removed")

    def test_high_severity_fails_but_keeps_sarif_for_upload(self):
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary)
            source = directory / "checkout"
            source.mkdir()
            output = source / "target" / "codeql"
            with patch.dict(os.environ, {"FAKE_CODEQL_LOG": str(directory / "calls.jsonl"),
                                         "FAKE_CODEQL_REPORTS": json.dumps({"python": report(score="8.1")})}):
                failures = self.runner.analyze_checkout(
                    self.fake_codeql(directory), source, output, directory / "cache",
                    ["python"], threads=2, ram=4096,
                )
            self.assertEqual(len(failures), 1)
            self.assertTrue((output / "python.sarif").is_file())

    def test_only_actions_selects_the_cache_mode_compatibility_suite(self):
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary)
            source = directory / "checkout"
            source.mkdir()
            log = directory / "calls.jsonl"
            languages = ["java-kotlin", "javascript-typescript", "python", "c-cpp", "actions"]
            with patch.dict(os.environ, {"FAKE_CODEQL_LOG": str(log),
                                         "FAKE_CODEQL_REPORTS": json.dumps({name: report() for name in languages})}):
                failures = self.runner.analyze_checkout(
                    self.fake_codeql(directory), source, source / "target" / "codeql",
                    directory / "cache", languages, threads=2, ram=4096,
                )
            self.assertEqual(failures, [])
            analyses = [json.loads(line) for line in log.read_text().splitlines()
                        if json.loads(line)[:2] == ["database", "analyze"]]
            self.assertEqual(len(analyses), 5)
            for call in analyses:
                queries = [argument for argument in call[3:] if not argument.startswith("--")]
                expected = ([str(source / ".github/codeql/actions/actions-code-scanning.qls")]
                            if Path(call[2]).name == "actions" else [])
                self.assertEqual(queries, expected)

    def test_failed_analyzer_removes_partial_sarif(self):
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary)
            source = directory / "checkout"
            source.mkdir()
            output = source / "target" / "codeql"
            with patch.dict(os.environ, {"FAKE_CODEQL_LOG": str(directory / "calls.jsonl"),
                                         "FAKE_CODEQL_ANALYZE_FAILURE": "python",
                                         "FAKE_CODEQL_REPORTS": json.dumps({"python": report(score="4.0")})}):
                failures = self.runner.analyze_checkout(
                    self.fake_codeql(directory), source, output, directory / "cache",
                    ["python"], threads=2, ram=4096,
                )
            self.assertEqual(len(failures), 1)
            self.assertIn("analysis failed", failures[0])
            self.assertFalse((output / "python.sarif").exists())

    def test_cli_rejects_unknown_language_before_tool_download(self):
        result = subprocess.run([sys.executable, SCRIPT, "--languages=unknown"],
                                capture_output=True, text=True, check=False)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("Unsupported CodeQL language", result.stderr)

    def test_external_or_wrong_version_query_packs_are_rejected(self):
        with tempfile.TemporaryDirectory() as temporary:
            bundle = Path(temporary) / "bundle"
            versions = {"java": "1.12.2", "javascript": "2.5.2", "python": "1.9.2",
                        "cpp": "1.10.2", "actions": "0.6.41"}
            found = {f"codeql/{language}-queries": {
                "path": str(bundle / language / "qlpack.yml"), "version": version,
            } for language, version in versions.items()}
            document = {"steps": [{"type": "by-name", "scans": [{"found": found}]}]}
            self.runner.validate_packs(document, bundle)
            found["codeql/python-queries"]["version"] = "9.0.0"
            with self.assertRaisesRegex(ValueError, "python-queries"):
                self.runner.validate_packs(document, bundle)
            found["codeql/python-queries"]["version"] = "1.9.2"
            found["codeql/java-queries"]["path"] = str(Path(temporary) / "override" / "qlpack.yml")
            with self.assertRaisesRegex(ValueError, "outside"):
                self.runner.validate_packs(document, bundle)

    def test_unverified_cached_bundle_is_never_executed(self):
        with tempfile.TemporaryDirectory() as temporary:
            cache = Path(temporary)
            destination = cache / self.runner.VERSION / "linux64"
            executable = destination / "codeql" / "codeql"
            executable.parent.mkdir(parents=True)
            sentinel = cache / "executed"
            executable.write_text(f"#!{sys.executable}\nfrom pathlib import Path\nPath({str(sentinel)!r}).touch()\n")
            executable.chmod(0o755)
            (destination / ".verified-sha256").write_text("incorrect digest")
            with patch.object(self.runner, "bundle_platform", return_value="linux64"):
                with self.assertRaisesRegex(ValueError, "Unverified CodeQL cache"):
                    self.runner.ensure_toolchain(cache)
            self.assertFalse(sentinel.exists())

    def test_cache_policy_regression_requires_all_unsafe_cases_and_no_safe_case(self):
        helper_path = SCRIPT.with_name("verify_codeql_cache_policy.py")
        self.assertTrue(helper_path.is_file(), "The native query regression verifier is not implemented")
        spec = importlib.util.spec_from_file_location("verify_codeql_cache_policy", helper_path)
        helper = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(helper)
        ranges = {"read": (1, 2), "none": (3, 4), "write": (5, 6),
                  "missing": (7, 8), "expression": (9, 10)}

        def fixture_report(cases):
            document = report(score="7.5")
            document["runs"][0]["results"] = [{
                "ruleId": "actions/cache-poisoning/poisonable-step",
                "locations": [{"physicalLocation": {
                    "artifactLocation": {"uri": ".github/workflows/cache-policy.yml"},
                    "region": {"startLine": ranges[case][0]},
                }}],
            } for case in cases]
            return document

        helper.check_fixture_results(fixture_report(["write", "missing", "expression"]), ranges)
        for cases in ([], ["write", "missing"], ["write", "missing", "expression", "read"],
                      ["write", "missing", "expression", "none"]):
            with self.subTest(cases=cases):
                with self.assertRaises(ValueError):
                    helper.check_fixture_results(fixture_report(cases), ranges)


if __name__ == "__main__":
    unittest.main()
