#!/usr/bin/env python3
"""Verify the required-check verdict using the same inputs as GitHub Actions."""

import json
import os
from pathlib import Path
import subprocess
import sys
import unittest


SCRIPT = Path(__file__).with_name("check_ci_results.py")
PRODUCT_JOBS = ("java-verify", "frontend-build", "docker-build")


class RequiredChecksTest(unittest.TestCase):
    def run_check(self, event="pull_request", classifier="success", docs_only="false",
                  product="success", *, overrides=None, missing=None):
        needs = {
            "change-scope": {"result": classifier, "outputs": {"docs_only": docs_only}},
            **{job: {"result": product, "outputs": {}} for job in PRODUCT_JOBS},
        }
        for job, result in (overrides or {}).items():
            needs[job]["result"] = result
        if missing:
            del needs[missing]
        return subprocess.run(
            [sys.executable, SCRIPT],
            env={**os.environ, "GITHUB_EVENT_NAME": event, "CI_NEEDS": json.dumps(needs)},
            capture_output=True,
            text=True,
            check=False,
        )

    def assert_rejected(self, result, detail):
        self.assertEqual(result.returncode, 1, result.stdout + result.stderr)
        self.assertIn(detail, result.stderr)

    def test_product_changes_require_three_successful_checks(self):
        self.assertEqual(self.run_check().returncode, 0)
        for job in PRODUCT_JOBS:
            for status in ("failure", "cancelled", "skipped"):
                with self.subTest(job=job, status=status):
                    self.assert_rejected(self.run_check(overrides={job: status}), job)

    def test_docs_only_change_accepts_intentional_product_skips(self):
        result = self.run_check(docs_only="true", product="skipped")
        self.assertEqual(result.returncode, 0, result.stderr)

    def test_docs_only_requires_successful_classification_and_validation(self):
        for status in ("failure", "cancelled", "skipped"):
            with self.subTest(status=status):
                result = self.run_check(classifier=status, docs_only="true", product="skipped")
                self.assert_rejected(result, "change-scope")

    def test_docs_only_rejects_failed_or_cancelled_product_jobs(self):
        for job in PRODUCT_JOBS:
            for status in ("failure", "cancelled"):
                with self.subTest(job=job, status=status):
                    result = self.run_check(docs_only="true", product="skipped", overrides={job: status})
                    self.assert_rejected(result, job)

    def test_pushes_require_valid_classifier_output(self):
        self.assertEqual(self.run_check(event="push").returncode, 0)
        self.assert_rejected(self.run_check(event="push", docs_only=""), "docs_only")

    def test_periodic_and_manual_runs_require_full_verification(self):
        for event in ("schedule", "workflow_dispatch"):
            with self.subTest(event=event):
                result = self.run_check(event=event, classifier="skipped", docs_only="")
                self.assertEqual(result.returncode, 0, result.stderr)
                result = self.run_check(event=event, classifier="skipped", docs_only="", product="skipped")
                self.assert_rejected(result, "java-verify")

    def test_missing_dependency_fails_even_for_docs(self):
        result = self.run_check(docs_only="true", product="skipped", missing="docker-build")
        self.assert_rejected(result, "docker-build")


if __name__ == "__main__":
    unittest.main()
