"""Verify the ten published Learning to Refocus sample stacks. No photos enter Git or CI."""
import argparse
from concurrent.futures import ThreadPoolExecutor
import json
from pathlib import Path

from fetch_focus_stack import fetch

REVISION = "49e5ad222f08f1d5a1cf934c953be8b740fa4ab5"
BASE = f"https://raw.githubusercontent.com/learn2refocus/learn2refocus.github.io/{REVISION}/assets/dataset-sample"
MANIFEST = Path(__file__).resolve().parents[1] / "examples/focus-pilot/public-scenes.json"
LABEL = {"S": "SHARP", "B": "BLURRED", "?": "INDETERMINATE"}


def prepare(root, offline, workers, screen):
    scenes = json.loads(MANIFEST.read_text(encoding="utf-8"))
    requests = []
    plans = []
    for scene in scenes:
        name = scene["id"]
        folder = scene["folder"]
        if len(scene["sha256"]) != 9 or len(set(scene["sha256"])) != 9:
            raise ValueError(f"{name}: expected nine different frames")
        frames = []
        for i, sha in enumerate(scene["sha256"]):
            url = f"{BASE}/{folder}/midsize/undistorted/RigCenter/focal_position_{i:04d}_frame_0000.jpg"
            path = f"{name}/frame{i}.jpg"
            requests.append((path, sha, url))
            frames.append(dict(file=path, sha256=sha, scale=1, dx=0, dy=0))
        details = scene["details"]
        plans.append(dict(id=name, criteria=[d["detail"] for d in details], plan=dict(
            revision=REVISION, frames=frames, crop=dict(x=0, y=0, width=640, height=896),
            regions=[dict(x=d["x"], y=d["y"], width=64, height=64) for d in details],
            trials=3, labels=[[LABEL[c] for c in d["screen"]] for d in details] if screen else None)))

    def verify(item):
        path, sha, url = item
        fetch(root, path, sha, offline, url=url)

    with ThreadPoolExecutor(workers) as pool:
        list(pool.map(verify, requests))
    path = root / ("screen.json" if screen else "unrated.json")
    data = json.dumps(plans, indent=2) + "\n"
    if path.exists():
        if path.read_text(encoding="utf-8") != data:
            raise ValueError(f"Existing plan differs, move it before regenerating: {path}")
    else:
        with path.open("x", encoding="utf-8") as out:
            out.write(data)
    print(f"{len(requests)} JPEGs verified. Suite: {path.resolve()}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("cache", type=Path)
    parser.add_argument("--workers", type=int, choices=range(1, 9), default=4)
    parser.add_argument("--offline", action="store_true", help="only verify existing downloads")
    parser.add_argument("--screen", action="store_true", help="include exploratory single-reviewer labels")
    args = parser.parse_args()
    prepare(args.cache, args.offline, args.workers, args.screen)
