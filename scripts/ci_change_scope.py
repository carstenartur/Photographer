#!/usr/bin/env python3
"""Classify GitHub push/PR changes for CI and Docker publication.

Only a nonempty diff of documentation paths may skip product builds. Unknown
bases require builds; Git errors fail the command without emitting a result.
"""

import argparse
import fnmatch
import os
import re
import subprocess
import sys


BUILD_INPUTS = {
    "docs/cr3-reference-manifest.md",
    "docs/cr3/imageio.md",
    "docs/cr3/import.md",
}
DOCUMENTATION_PATTERNS = (
    "README.md", "docs/*.md", "docs/screenshots/*.png", "docs/screenshots/*.webp",
)


def git(*arguments):
    return subprocess.run(["git", *arguments], check=True,
                          capture_output=True).stdout


def resolve_commit(ref):
    return git("rev-parse", "--verify", "--end-of-options",
               f"{ref}^{{commit}}").decode("ascii").strip()


def documentation_only(event, before, fetch_missing):
    if event == "pull_request":
        # GitHub checks out a test merge; its first parent is the tested base.
        resolve_commit("HEAD^2")
        base = resolve_commit("HEAD^1")
    elif event == "push":
        if not before or re.fullmatch(r"0+", before):
            return False
        if not re.fullmatch(r"[0-9a-fA-F]{40}|[0-9a-fA-F]{64}", before):
            raise ValueError("push base must be a complete commit SHA")
        try:
            base = resolve_commit(before)
        except subprocess.CalledProcessError:
            if not fetch_missing:
                raise
            git("fetch", "--no-tags", "--depth=1", "origin", before)
            base = resolve_commit(before)
    else:
        return False

    changed = git("diff", "--name-only", "--no-renames", "-z", base, "HEAD", "--")
    paths = [os.fsdecode(path) for path in changed.split(b"\0") if path]
    return bool(paths) and all(
        path not in BUILD_INPUTS and any(
            fnmatch.fnmatchcase(path, pattern) for pattern in DOCUMENTATION_PATTERNS
        )
        for path in paths
    )


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--event", required=True)
    parser.add_argument("--before", default="")
    parser.add_argument("--fetch-missing", action="store_true")
    arguments = parser.parse_args()
    try:
        result = documentation_only(arguments.event, arguments.before,
                                    arguments.fetch_missing)
    except (OSError, ValueError, subprocess.CalledProcessError) as error:
        print(f"Unable to classify changes: {error}", file=sys.stderr)
        if isinstance(error, subprocess.CalledProcessError) and error.stderr:
            print(os.fsdecode(error.stderr).rstrip(), file=sys.stderr)
        return 1
    print(f"docs_only={str(result).lower()}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
