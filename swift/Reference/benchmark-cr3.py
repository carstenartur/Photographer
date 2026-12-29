#!/usr/bin/env python3
"""Compare resident CR3 -> fresh 14-bit raster on Linux. See benchmark-cr3.md."""
import argparse
import hashlib
import json
import os
import platform
import statistics
import subprocess
import tempfile
import time
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
SAMPLES = ROOT / "canon-cr3-imageio/src/test/resources/samples"
# Same complete rasters as CR3Tests.testFullSensors.
EXPECTED = {
    SAMPLES / "sample.cr3": (5632, 3710, "cf6ddb011218e0cb"),
    SAMPLES / "research/g5xm2-detail-iso1600-ss0p4s-ff1p6-iq3-20260511-201012-02.cr3":
        (5632, 3710, "10eaaac0dfa62e5e"),
    SAMPLES / "eosr-iso-mid.cr3": (6888, 4546, "5f798ec7cae68a1e"),
}
# External adaptive C-RAW originals are identified by file digest, regardless of filename.
ADAPTIVE = {
    "df33cf394573645ce03dea1b2e9f0b5cc2b7734e9e3391ee7114151414cf2812":
        (6188, 4120, "ded418e82cfb059f"),
    "a5f4935e0331cc16003c0b1ab6c657272739e82175557aaae576e78a8262511b":
        (5248, 3510, "75038bcfcaec1139"),
}
SLF4J = Path(os.environ.get(
    "SLF4J_API", Path.home() / ".m2/repository/org/slf4j/slf4j-api/2.0.17/slf4j-api-2.0.17.jar"))
VECTOR = ["--add-modules", "jdk.incubator.vector"]


def build(work, args):
    if not SLF4J.is_file():
        raise FileNotFoundError("Set SLF4J_API to the local slf4j-api jar")
    java_sources = os.pathsep.join(map(str, sorted(ROOT.glob("canon-cr3-*/src/main/java"))))
    vector_kernel = ROOT / ("canon-cr3-codec/src/main/java25/com/photographer/"
                            "focusstack/cr3/raw/codec/CrxWaveletVectors.java")
    subprocess.run(["javac", "-proc:none", *VECTOR, "-cp", SLF4J, "-sourcepath", java_sources,
                    "-d", work, HERE / "BenchmarkCR3.java", vector_kernel], check=True)

    def link(build_dir, name, options):
        objects = sorted((build_dir / "Photographer.build").glob("*.swift.o"))
        if not objects:
            raise FileNotFoundError(f"No SwiftPM release objects in {build_dir}")
        simd = build_dir / "CPhotographerSIMD.build"
        if simd.is_dir():
            objects.extend(sorted(simd.glob("*.o")))
            options.extend(["-I", simd])
        subprocess.run(["swiftc", "-O", *options, "-I", build_dir / "Modules",
                        HERE / "BenchmarkCR3.swift", *objects, "-o", work / name], check=True)

    if not args.swift_bin:
        subprocess.run(["swift", "build", "-c", "release", "--target", "Photographer"],
                       cwd=ROOT, check=True)
    link(args.swift_bin or ROOT / ".build/release", "Swift", [])
    if args.baseline_bin:
        link(args.baseline_bin, "Original", ["-D", "BASELINE"])


def monitored(command, cpus, rss_mib):
    """Apply affinity before exec, watch the process high-water mark including JVM overhead."""
    peak = 0
    with tempfile.TemporaryFile(mode="w+t") as output:
        mask = os.sched_getaffinity(0)
        try:
            os.sched_setaffinity(0, cpus)
            child = subprocess.Popen(command, stdout=output)
        finally:
            os.sched_setaffinity(0, mask)
        try:
            status = Path(f"/proc/{child.pid}/status")
            while child.poll() is None:
                try:
                    for line in status.read_text().splitlines():
                        if line.startswith("VmHWM:"):
                            peak = max(peak, int(line.split()[1]))
                            break
                except (FileNotFoundError, ProcessLookupError):
                    break
                if peak > 1024 * rss_mib:
                    raise MemoryError(f"Process RSS exceeded {rss_mib} MiB ({peak} KiB)")
                time.sleep(0.01)
            if child.wait():
                raise subprocess.CalledProcessError(child.returncode, command)
        finally:
            if child.poll() is None:
                child.kill()
                child.wait()
        output.seek(0)
        return output.read().splitlines(), peak


def run_block(work, args, image, workers, cpus, engine, expected):
    if engine == "Java":
        command = ["java", *VECTOR, "-Djava.awt.headless=true", "-XX:+UseSerialGC",
                   f"-XX:ActiveProcessorCount={workers}", f"-Xmx{args.rss_mib}m",
                   "-cp", os.pathsep.join(map(str, [work, SLF4J])), "BenchmarkCR3"]
    else:
        command = [work / engine]
    lines, peak = monitored([*command, image, str(workers), str(args.warmup), str(args.trials)],
                            cpus, args.rss_mib)
    if len(lines) != 1 + args.warmup + args.trials:
        raise ValueError(f"{engine} returned incomplete data")
    entries = []
    for trial, line in enumerate(lines[1:], start=1-args.warmup):
        index, width, height, digest, wall, cpu, high = line.split()
        fingerprint = (int(width), int(height), digest)
        if expected is None:
            expected = fingerprint
        if fingerprint != expected or int(index) != trial:
            raise ValueError(f"{engine} {image.name} trial {trial}: {line} vs {expected}")
        peak = max(peak, int(high))
        entries.append(dict(trial=trial, wall_ns=int(wall), cpu_ns=int(cpu), high_kib=int(high),
                            fingerprint=digest))
    if peak > args.rss_mib * 1024:
        raise MemoryError(f"{engine} exceeded RSS budget ({peak} KiB)")
    return dict(name=image.name, workers=workers, cpus=cpus, engine=engine,
                baseline_kib=int(lines[0]), peak_kib=peak, trials=entries), expected


def summarize(blocks):
    measured = [t for block in blocks for t in block["trials"] if t["trial"] > 0]
    wall = [t["wall_ns"] / 1e6 for t in measured]
    return dict(name=blocks[0]["name"], workers=blocks[0]["workers"], engine=blocks[0]["engine"],
                trials=len(measured), median_wall_ms=statistics.median(wall),
                min_wall_ms=min(wall), max_wall_ms=max(wall),
                median_cpu_ms=statistics.median(t["cpu_ns"] for t in measured) / 1e6,
                baseline_mib=statistics.median(b["baseline_kib"] for b in blocks) / 1024,
                first_peak_mib=max(b["trials"][0]["high_kib"] for b in blocks) / 1024,
                peak_mib=max(b["peak_kib"] for b in blocks) / 1024)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, required=True, help="new JSON report path")
    parser.add_argument("--swift-bin", type=Path, help="existing SwiftPM release build directory")
    parser.add_argument("--baseline-bin", type=Path, help="original serial SwiftPM release build")
    parser.add_argument("--workers", type=int, nargs="+", default=[1, 4], choices=range(1, 5))
    parser.add_argument("--trials", type=int, default=5, help="timed decodes per fresh process")
    parser.add_argument("--warmup", type=int, default=2, help="warm-up decodes per fresh process")
    parser.add_argument("--rss-mib", type=int, default=1024)
    parser.add_argument("images", type=Path, nargs="*", default=list(EXPECTED))
    args = parser.parse_args()
    if platform.system() != "Linux":
        parser.error("Linux is required for CPU affinity and RSS monitoring")
    cpus = sorted(os.sched_getaffinity(0))
    if max(args.workers) > len(cpus) or len(set(args.workers)) != len(args.workers):
        parser.error("Select distinct worker counts within the available CPU mask")
    if min(args.trials, args.warmup, args.rss_mib) < 1:
        parser.error("Trials, warm-ups and RSS limits must be positive")
    if args.output.exists() or len({p.name for p in args.images}) != len(args.images):
        parser.error("Use a new report path and distinct image names")
    java_version = subprocess.check_output(["java", "--version"], text=True).strip()
    if java_version.split()[1].split(".")[0] != "25":
        parser.error("Use JDK 25 for the optional Java CRX vector kernel")
    report = dict(platform=platform.platform(), java=java_version,
                  swift=subprocess.check_output(["swiftc", "--version"], text=True).strip(),
                  rss_mib=args.rss_mib, warmup=args.warmup, trials_per_process=args.trials,
                  inputs={}, blocks=[], summary=[], complete=False)
    with tempfile.TemporaryDirectory() as work_dir:
        work = Path(work_dir)
        build(work, args)
        args.output.touch(exist_ok=False)
        for path in args.images:
            image = path.resolve()
            data = dict(sha256=hashlib.sha256(image.read_bytes()).hexdigest())
            expected = EXPECTED.get(image) or ADAPTIVE.get(data["sha256"])
            report["inputs"][image.name] = data
            for workers in args.workers:
                engines = ["Java", "Swift"]
                if workers == 1 and args.baseline_bin:
                    engines.insert(1, "Original")
                groups = {name: [] for name in engines}
                for engine in engines + engines[::-1]:
                    print(f"{image.name} {workers} CPU(s) {engine}", flush=True)
                    block, expected = run_block(work, args, image, workers, cpus[:workers], engine, expected)
                    data["sensor"] = expected
                    groups[engine].append(block)
                    report["blocks"].append(block)
                    args.output.write_text(json.dumps(report, indent=2) + "\n")
                for group in groups.values():
                    summary = summarize(group)
                    report["summary"].append(summary)
                    print(("{engine:>8} wall {median_wall_ms:.1f} ms, CPU {median_cpu_ms:.1f} ms, "
                           "loaded {baseline_mib:.1f} MiB, first peak {first_peak_mib:.1f} MiB, "
                           "total peak {peak_mib:.1f} MiB").format(**summary), flush=True)
        report["complete"] = True
        args.output.write_text(json.dumps(report, indent=2) + "\n")


if __name__ == "__main__":
    main()
