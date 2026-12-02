#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Build and run POSIX reference checks; set ARM_CC for an optional ARMv7-A object check."""
import argparse
import os
from pathlib import Path
import shlex
import subprocess
import sys


def run(args):
    print("+", shlex.join(str(a) for a in args), flush=True)
    subprocess.run(args, check=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--sanitize", action="store_true", help="enable address and undefined behavior sanitizers")
    args = parser.parse_args()
    module = Path(__file__).resolve().parents[1]
    native = module / "native"
    out = module / "target/native"
    if args.sanitize:
        out = out / "sanitized"
    out.mkdir(parents=True, exist_ok=True)
    warnings = ["-std=c11", "-Wall", "-Wextra", "-Wpedantic", "-Werror",
                "-Wconversion", "-Wshadow", "-Wstrict-prototypes", "-I", native / "include"]
    compiler = shlex.split(os.environ.get("CC", "cc")) + warnings
    compiler += (["-g", "-O1", "-fno-omit-frame-pointer", "-fsanitize=address,undefined"]
                 if args.sanitize else ["-O2"])
    crypto = native / "src/crypto.c"
    protocol = native / "src/protocol.c"
    platform = native / "reference/platform.c"
    sample = native / "examples/sample_module.c"
    apple = sys.platform == "darwin"
    links = [] if apple else ["-ldl"]
    sample_output = out / "sample-module.so"
    run(compiler + ["-fPIC", "-dynamiclib" if apple else "-shared", sample, "-o", sample_output])
    for name, sources, libraries in [
        ("test-protocol", [crypto, protocol, native / "tests/test_protocol.c"], []),
        ("test-reference", [platform, native / "tests/test_reference.c"], links),
        ("pce-reference", [crypto, protocol, platform, native / "reference/server.c"], links),
    ]:
        run(compiler + sources + libraries + ["-o", out / name])
    run([out / "test-protocol"])
    run([out / "test-reference", sample_output])
    run([sys.executable, native / "tests/test_listener.py", out / "pce-reference"])

    arm = os.environ.get("ARM_CC")
    if arm:
        for source in [crypto, protocol, sample]:
            run(shlex.split(arm) + warnings + ["-march=armv7-a", "-marm", "-Os", "-ffreestanding",
                                               "-fno-builtin", "-c", source,
                                               "-o", out / (source.stem + ".arm.o")])


if __name__ == "__main__":
    main()
