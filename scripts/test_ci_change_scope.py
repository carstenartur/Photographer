#!/usr/bin/env python3
"""Exercise CI change classification with real Git histories.

Also discovered by: mvn -B --no-transfer-progress -N -P repository-checks test
"""

import pathlib
import subprocess
import sys
import tempfile
import unittest


SCRIPT = pathlib.Path(__file__).with_name("ci_change_scope.py").resolve()


class ChangeScopeTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.repo = pathlib.Path(self.temporary.name) / "repository"
        self.repo.mkdir()
        self.git("init", "--quiet", "--initial-branch=main")
        self.git("config", "user.name", "CI policy test")
        self.git("config", "user.email", "ci-policy@example.invalid")
        self.git("config", "commit.gpgsign", "false")
        self.write("README.md", "Initial documentation\n")
        self.base = self.commit()

    def git(self, *arguments, cwd=None):
        return subprocess.run(
            ["git", *arguments], cwd=cwd or self.repo, check=True,
            capture_output=True, text=True,
        ).stdout.strip()

    def write(self, name, content="Changed content\n"):
        path = self.repo / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(content, encoding="utf-8")

    def commit(self):
        self.git("add", "--all")
        self.git("commit", "--quiet", "-m", "Test change")
        return self.git("rev-parse", "HEAD")

    def classify(self, *, before=None, event="push", fetch=False, cwd=None):
        command = [sys.executable, str(SCRIPT), "--event", event]
        command.extend(["--before", self.base if before is None else before])
        if fetch:
            command.append("--fetch-missing")
        return subprocess.run(command, cwd=cwd or self.repo,
                              capture_output=True, text=True)

    def assert_scope(self, expected, **arguments):
        result = self.classify(**arguments)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(f"docs_only={str(expected).lower()}\n", result.stdout)

    def assert_error(self, **arguments):
        result = self.classify(**arguments)
        self.assertNotEqual(0, result.returncode)
        self.assertEqual("", result.stdout)
        self.assertTrue(result.stderr)

    def test_documentation_and_screenshots_skip_product_builds(self):
        for path in ("README.md", "docs/guide.md", "docs/cr3/nested guide.md",
                     "docs/screenshots/start.png", "docs/screenshots/nested/ui.webp"):
            self.write(path)
        self.commit()
        self.assert_scope(True)

    def test_build_consumed_markdown_requires_product_builds(self):
        for path in ("docs/cr3-reference-manifest.md", "docs/cr3/imageio.md",
                     "docs/cr3/import.md"):
            with self.subTest(path=path):
                before = self.git("rev-parse", "HEAD")
                self.write(path)
                self.commit()
                self.assert_scope(False, before=before)

    def test_mixed_product_and_documentation_changes_require_builds(self):
        self.write("README.md")
        self.write("app/src/Example.java")
        self.commit()
        self.assert_scope(False)

    def test_unknown_paths_require_builds(self):
        self.write("LICENSE")
        self.commit()
        self.assert_scope(False)

    def test_empty_diff_requires_builds(self):
        self.assert_scope(False)

    def test_missing_or_zero_push_base_requires_builds(self):
        for before in ("", "0" * 40):
            with self.subTest(before=before):
                self.assert_scope(False, before=before)

    def test_scheduled_and_manual_runs_require_builds(self):
        for event in ("schedule", "workflow_dispatch"):
            with self.subTest(event=event):
                self.assert_scope(False, event=event)

    def test_deleted_product_file_requires_builds(self):
        self.write("app/src/Example.java")
        before = self.commit()
        (self.repo / "app/src/Example.java").unlink()
        self.commit()
        self.assert_scope(False, before=before)

    def test_rename_from_product_into_docs_requires_builds(self):
        self.write("app/src/Example.java")
        before = self.commit()
        (self.repo / "docs").mkdir()
        self.git("mv", "app/src/Example.java", "docs/Example.md")
        self.commit()
        self.assert_scope(False, before=before)

    def test_rename_between_documentation_paths_skips_builds(self):
        (self.repo / "docs").mkdir()
        self.git("mv", "README.md", "docs/renamed guide.md")
        self.commit()
        self.assert_scope(True)

    def test_newlines_in_names_do_not_disguise_product_paths(self):
        self.write("README.md\ndocs/fake.md")
        self.commit()
        self.assert_scope(False)

    def test_pr_diff_excludes_changes_already_on_base_branch(self):
        self.git("checkout", "--quiet", "-b", "topic")
        self.write("docs/guide.md")
        self.commit()
        self.git("checkout", "--quiet", "main")
        self.write("app/src/Example.java")
        self.commit()
        self.git("merge", "--quiet", "--no-ff", "topic", "-m", "PR test merge")
        self.assert_scope(True, event="pull_request")

    def test_pr_requires_a_test_merge_commit(self):
        self.assert_error(event="pull_request")

    def test_unavailable_base_is_an_error_without_fetch(self):
        self.assert_error(before="a" * 40)

    def test_failed_fetch_does_not_report_docs_only(self):
        self.assert_error(before="a" * 40, fetch=True)

    def test_invalid_push_base_is_an_error(self):
        self.assert_error(before="--upload-pack=unexpected")

    def test_shallow_push_fetches_the_exact_missing_base(self):
        self.write("docs/first.md")
        self.commit()
        self.write("docs/second.md")
        self.commit()
        shallow = pathlib.Path(self.temporary.name) / "shallow"
        self.git("clone", "--quiet", "--depth=2", self.repo.as_uri(), str(shallow))
        self.assert_error(cwd=shallow)
        self.assert_scope(True, cwd=shallow, fetch=True)


if __name__ == "__main__":
    unittest.main()
