#!/usr/bin/env python3
"""Transfer Maven artifacts between a local repository and a BuildKit cache mount."""

import argparse
import csv
import io
from pathlib import Path
import shutil
import subprocess
import tempfile
import uuid


PROJECT_ROOT = Path(__file__).resolve().parent.parent


def build_cache_target(target, builder, arguments):
    # A fresh build argument reruns the transfer without pruning the mount.
    # --no-cache also clears referenced cache mounts before the build starts.
    command = ["docker", "buildx", "build", "--file", str(PROJECT_ROOT / "Dockerfile"),
               "--target", target,
               "--build-arg", f"MAVEN_CACHE_TRANSFER={uuid.uuid4().hex}"]
    if builder:
        command.extend(["--builder", builder])
    subprocess.run([*command, *arguments, str(PROJECT_ROOT)], check=True)


def merge_artifacts(exported, repository):
    if exported.is_symlink() or not exported.is_dir():
        raise ValueError("Docker did not produce a regular Maven cache export directory")
    entries = list(exported.rglob("*"))
    if not any(source.is_file() for source in entries):
        raise ValueError("Docker exported an empty Maven cache; use the same builder "
                         "for restore, build and save")
    # Validate the complete export before writing, including existing destination
    # directories, so symlinks cannot redirect writes outside this repository.
    for source in entries:
        if source.is_symlink():
            raise ValueError(f"Maven cache export contains a symlink: {source}")
        if not (source.is_dir() or source.is_file()):
            raise ValueError(f"Maven cache export contains a special file: {source}")
        destination = repository / source.relative_to(exported)
        while destination != repository:
            if destination.is_symlink():
                raise ValueError(f"Maven cache destination contains a symlink: {destination}")
            destination = destination.parent

    count = 0
    for source in entries:
        destination = repository / source.relative_to(exported)
        if source.is_dir():
            destination.mkdir(parents=True, exist_ok=True)
            continue
        destination.parent.mkdir(parents=True, exist_ok=True)
        temporary = None
        try:
            with tempfile.NamedTemporaryFile(dir=destination.parent, prefix=".cache-",
                                             delete=False) as output:
                temporary = Path(output.name)
                with source.open("rb") as artifact:
                    shutil.copyfileobj(artifact, output)
            shutil.copystat(source, temporary)
            temporary.replace(destination)
        finally:
            if temporary is not None:
                temporary.unlink(missing_ok=True)
        count += 1
    return count


def transfer(mode, repository, builder=None):
    repository.mkdir(parents=True, exist_ok=True)
    if mode == "restore":
        build_cache_target("maven-cache-restore", builder, [
            "--build-context", f"maven-repository={repository}",
            "--output", "type=cacheonly",
        ])
        print(f"Restored Maven cache mount from {repository}", flush=True)
        return

    # Export beside the repository, then merge files. An unsuccessful Docker
    # export never deletes or replaces the user's existing repository directory.
    with tempfile.TemporaryDirectory(prefix=".maven-cache-export-",
                                     dir=repository.parent) as directory:
        exported = Path(directory) / "repository"
        output = io.StringIO()
        csv.writer(output, lineterminator="").writerow([
            "type=local", f"dest={exported}",
        ])
        build_cache_target("maven-cache-export", builder, [
            "--output", output.getvalue(),
        ])
        count = merge_artifacts(exported, repository)
        print(f"Saved {count} Maven cache files to {repository}", flush=True)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=("restore", "save"))
    parser.add_argument("--repository", required=True, help="Host Maven repository directory")
    parser.add_argument("--builder", help="Buildx builder; defaults to the current local builder")
    arguments = parser.parse_args(argv)
    if not arguments.repository.strip():
        parser.error("--repository must not be empty")
    try:
        transfer(arguments.mode, Path(arguments.repository).expanduser().resolve(),
                 arguments.builder)
    except (OSError, ValueError, subprocess.CalledProcessError) as error:
        parser.exit(1, f"{parser.prog}: {error}\n")


if __name__ == "__main__":
    main()
