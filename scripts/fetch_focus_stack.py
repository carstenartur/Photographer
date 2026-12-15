"""Populate a local, verified cache of jjjsood's Canon R5 Mark II focus stack (CC BY 4.0)."""
import argparse
import hashlib
import http.client
import json
import os
import shutil
import tempfile
import time
import urllib.request
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

REVISION = "0f8256edf2d2e3f1f1ea162f78a8bca36eb6915c"
BASE = f"https://huggingface.co/datasets/jjjsood/focus-stack-sample/resolve/{REVISION}/"
SUMS = "79be1ffb1d420f2a9d014aea6d2894644809f2e70026bdb7b8d12764298f6a1d"


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def fetch(root, name, expected, offline, *, url=None, byte_range=None):
    path = root / name
    if path.is_file() and digest(path) == expected:
        return
    if offline:
        raise IOError(f"Missing or corrupt cache entry: {name}")
    path.parent.mkdir(parents=True, exist_ok=True)
    request = url or BASE + name
    if byte_range is not None:
        start, length, total = byte_range
        interval = f"{start}-{start + length - 1}"
        request = urllib.request.Request(request, headers={"Range": f"bytes={interval}"})
    for attempt in range(4):
        with tempfile.NamedTemporaryFile(dir=path.parent, delete=False) as tmp:
            part = Path(tmp.name)
        try:
            with urllib.request.urlopen(request, timeout=60) as response, part.open("wb") as out:
                if byte_range is None:
                    shutil.copyfileobj(response, out)
                else:
                    if response.status != 206 or response.headers.get("Content-Range") != f"bytes {interval}/{total}":
                        raise ValueError(f"Unexpected byte range for {name}")
                    block = response.read(length + 1)
                    if len(block) != length:
                        raise IOError(f"Unexpected block length for {name}")
                    out.write(block)
            if digest(part) != expected:
                raise IOError(f"SHA-256 mismatch: {name}")
            os.replace(part, path)
            return
        except (OSError, http.client.HTTPException) as exc:
            if attempt == 3:
                raise IOError(f"Unable to cache {name}") from exc
            time.sleep(2 ** attempt)
        finally:
            part.unlink(missing_ok=True)


def indices(count):
    if not 2 <= count <= 999:
        raise ValueError("Select 2..999 frames")
    return [round(998 * i / (count - 1)) for i in range(count)]


def prepare(root, count, workers, offline):
    names = [f"raw/frame_{i:03}.CR3" for i in indices(count)]
    fetch(root, "SHA256SUMS", SUMS, offline)
    hashes = {path: sha for sha, path in (line.split() for line in
              (root / "SHA256SUMS").read_text(encoding="ascii").splitlines())}
    with ThreadPoolExecutor(workers) as pool:
        for i, _ in enumerate(pool.map(lambda name: fetch(root, name, hashes[name], offline), names), 1):
            if i % 10 == 0 or i == count:
                print(f"{i}/{count} RAWs verified", flush=True)
    # A fixed sensor crop, without optical labels. Never overwrite a customized plan.
    plan = root / f"r5-{count}.json"
    if not plan.exists():
        spec = {"revision": REVISION, "frames": [
            {"file": name, "sha256": hashes[name], "scale": 1, "dx": 0, "dy": 0} for name in names],
            "crop": {"x": 2420, "y": 1100, "width": 512, "height": 512},
            "regions": [{"x": x, "y": y, "width": 96, "height": 96}
                        for x, y in [(48, 336), (208, 192), (352, 48)]],
            "trials": 3, "labels": None}
        with plan.open("x", encoding="utf-8") as out:
            json.dump(spec, out, indent=2)
            out.write("\n")
    print(f"Plan: {plan.resolve()}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("cache", type=Path)
    parser.add_argument("--count", type=int, default=65, help="evenly spaced over the full sweep (999 for all)")
    parser.add_argument("--workers", type=int, choices=range(1, 9), default=4)
    parser.add_argument("--offline", action="store_true", help="verify without fetching or repairing")
    args = parser.parse_args()
    prepare(args.cache, args.count, args.workers, args.offline)
