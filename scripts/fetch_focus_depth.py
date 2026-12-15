"""Verify the paired test split of the mDFF dataset (Hazirbas et al., CC BY 4.0)."""
import argparse
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

from fetch_focus_stack import fetch

URL = "https://cvg.cit.tum.de/webarchive/hazirbas/mDFF/mDFF-dataset_cropped_clipped.h5"
SUMS = Path(__file__).resolve().parents[1] / "examples/focus-pilot/mdff.sha256"
# Contiguous little-endian float32 arrays in this HDF5 revision. Skip the training and validation sets.
LAYOUT = {"stack": (18_289_923_736, 10 * 309 * 552 * 3 * 4), "disp": (18_719_755_096, 309 * 552 * 4)}
TOTAL = 18_734_082_808


def prepare(root, offline, workers):
    hashes = {name: sha for sha, name in (line.split() for line in SUMS.read_text(encoding="ascii").splitlines())}

    def pair(i):
        for kind, (offset, size) in LAYOUT.items():
            name = f"{kind}{i}.bin"
            fetch(root, name, hashes[name], offline, url=URL, byte_range=(offset + i * size, size, TOTAL))

    with ThreadPoolExecutor(workers) as pool:
        list(pool.map(pair, range(21)))
    print(f"Verified 21 focal stacks and depth maps in {root.resolve()}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("cache", type=Path)
    parser.add_argument("--workers", type=int, choices=range(1, 5), default=2)
    parser.add_argument("--offline", action="store_true", help="verify local files only")
    args = parser.parse_args()
    prepare(args.cache, args.offline, args.workers)
