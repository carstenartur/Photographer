#!/usr/bin/env python3
"""Exercise the local cache CLI with a subprocess replacing Docker Buildx."""

import csv
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest


SCRIPT = Path(__file__).with_name("docker_maven_cache.py").resolve()


class DockerMavenCacheTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.directory = Path(temporary.name)
        self.repository = self.directory / "maven repository, cached"
        self.repository.mkdir()
        self.export = self.directory / "export"
        self.export.mkdir()
        self.calls = self.directory / "calls.jsonl"
        docker = self.directory / "docker"
        docker.write_text(f"#!{sys.executable}\n" + """
import csv
import json
import os
from pathlib import Path
import shutil
import sys

arguments = sys.argv[1:]
with Path(os.environ['CACHE_TEST_CALLS']).open('a') as stream:
    stream.write(json.dumps(arguments) + '\\n')
if os.environ.get('CACHE_TEST_FAIL'):
    print('simulated Docker failure', file=sys.stderr)
    sys.exit(7)
if arguments[arguments.index('--target') + 1] == 'maven-cache-export':
    if not os.environ.get('CACHE_TEST_NO_EXPORT'):
        output = dict(item.split('=', 1) for item in next(csv.reader([
            arguments[arguments.index('--output') + 1]])))
        shutil.copytree(os.environ['CACHE_TEST_EXPORT'], output['dest'], symlinks=True)
""", encoding="utf-8")
        docker.chmod(0o755)
        self.environment = {
            **os.environ,
            "PATH": str(self.directory) + os.pathsep + os.environ.get("PATH", ""),
            "CACHE_TEST_CALLS": str(self.calls),
            "CACHE_TEST_EXPORT": str(self.export),
        }

    def invoke(self, mode, *, builder="fixture-builder", extra_env=None):
        arguments = [sys.executable, str(SCRIPT), mode,
                     "--repository", str(self.repository)]
        if builder is not None:
            arguments.extend(["--builder", builder])
        return subprocess.run(arguments, cwd=self.directory,
                              env={**self.environment, **(extra_env or {})},
                              capture_output=True, text=True, timeout=10)

    def recorded_call(self):
        calls = [json.loads(line) for line in self.calls.read_text().splitlines()]
        self.assertEqual(1, len(calls))
        return calls[0]

    def write(self, root, name, content):
        path = root / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(content, encoding="utf-8")
        return path

    def test_restore_uses_explicit_context_builder_without_pruning_cache_mounts(self):
        self.write(self.repository, "org/example/old.jar", "keep")
        result = self.invoke("restore")
        self.assertEqual(0, result.returncode, result.stderr)
        arguments = self.recorded_call()
        self.assertEqual(["buildx", "build"], arguments[:2])
        self.assertEqual("fixture-builder", arguments[arguments.index("--builder") + 1])
        self.assertEqual("maven-cache-restore", arguments[arguments.index("--target") + 1])
        self.assertNotIn("--no-cache", arguments)
        self.assertIn("maven-repository=" + str(self.repository), arguments)
        self.assertEqual(str(SCRIPT.parent.parent / "Dockerfile"),
                         arguments[arguments.index("--file") + 1])
        self.assertEqual(str(SCRIPT.parent.parent), arguments[-1])
        self.assertEqual("keep", (self.repository / "org/example/old.jar").read_text())

    def test_restore_can_use_the_current_local_builder(self):
        result = self.invoke("restore", builder=None)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertNotIn("--builder", self.recorded_call())

    def test_save_merges_artifacts_and_preserves_existing_other_files(self):
        self.write(self.repository, "org/example/old.jar", "keep")
        self.write(self.repository, "org/example/new.jar", "before")
        self.write(self.export, "org/example/new.jar", "after")
        self.write(self.export, "org/example/new.pom", "pom")
        result = self.invoke("save")
        self.assertEqual(0, result.returncode, result.stderr)
        arguments = self.recorded_call()
        self.assertNotIn("--no-cache", arguments)
        self.assertEqual("maven-cache-export", arguments[arguments.index("--target") + 1])
        options = dict(item.split("=", 1) for item in next(csv.reader([
            arguments[arguments.index("--output") + 1]])))
        destination = Path(options["dest"])
        self.assertEqual(self.repository.parent, destination.parent.parent)
        self.assertFalse(destination.exists(), "temporary export must be cleaned up")
        self.assertEqual("keep", (self.repository / "org/example/old.jar").read_text())
        self.assertEqual("after", (self.repository / "org/example/new.jar").read_text())
        self.assertEqual("pom", (self.repository / "org/example/new.pom").read_text())

    def test_save_failure_preserves_the_host_repository(self):
        artifact = self.write(self.repository, "org/example/old.jar", "keep")
        result = self.invoke("save", extra_env={"CACHE_TEST_FAIL": "1"})
        self.assertNotEqual(0, result.returncode)
        self.assertIn("simulated Docker failure", result.stderr)
        self.assertEqual("keep", artifact.read_text())

    def test_success_without_export_is_reported_as_failure(self):
        result = self.invoke("save", extra_env={"CACHE_TEST_NO_EXPORT": "1"})
        self.assertNotEqual(0, result.returncode)
        self.assertIn("export", result.stderr.lower())
        self.recorded_call()

    def test_each_transfer_gets_a_fresh_layer_key_without_pruning_mounts(self):
        self.write(self.export, "org/example/new.jar", "new")
        for mode in ("restore", "restore", "save", "save"):
            result = self.invoke(mode)
            self.assertEqual(0, result.returncode, result.stderr)
        calls = [json.loads(line) for line in self.calls.read_text().splitlines()]
        keys = []
        for arguments in calls:
            self.assertNotIn("--no-cache", arguments)
            self.assertNotIn("--no-cache-filter", arguments)
            value = arguments[arguments.index("--build-arg") + 1]
            self.assertRegex(value, r"^MAVEN_CACHE_TRANSFER=[a-f0-9]{32}$")
            keys.append(value)
        self.assertEqual(4, len(set(keys)))

    def test_empty_export_fails_without_removing_existing_artifacts(self):
        artifact = self.write(self.repository, "org/example/old.jar", "keep")
        result = self.invoke("save")
        self.assertNotEqual(0, result.returncode)
        self.assertIn("empty Maven cache", result.stderr)
        self.assertEqual("keep", artifact.read_text())

    def test_exported_symlink_cannot_copy_outside_the_repository(self):
        external = self.write(self.directory, "outside.txt", "private")
        (self.export / "linked.jar").symlink_to(external)
        result = self.invoke("save")
        self.assertNotEqual(0, result.returncode)
        self.assertIn("symlink", result.stderr.lower())
        self.assertFalse((self.repository / "linked.jar").exists())

    def test_destination_symlink_cannot_redirect_artifact_writes(self):
        outside = self.directory / "outside"
        outside.mkdir()
        external = self.write(outside, "artifact.jar", "keep")
        (self.repository / "org").symlink_to(outside, target_is_directory=True)
        self.write(self.export, "org/artifact.jar", "replace")
        result = self.invoke("save")
        self.assertNotEqual(0, result.returncode)
        self.assertIn("symlink", result.stderr.lower())
        self.assertEqual("keep", external.read_text())


if __name__ == "__main__":
    unittest.main()
