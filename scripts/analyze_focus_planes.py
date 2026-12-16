"""Summarise the opt-in Java focus-plane replay, using only Python's standard library.

mDFF stores no reliable focus-distance vector. Its label-to-metre lookup below is a
leave-one-scene-out categorical diagnostic, not camera/lens calibration. Ground truth
never enters the Java estimator, and the evaluated scene never enters its lookup.
"""
import argparse
from array import array
import csv
from dataclasses import dataclass
import gzip
import json
import math
from pathlib import Path
import statistics


@dataclass
class Samples:
    scene: str
    variant: str
    coordinates: array
    depth: array
    plane: array
    confidence: array
    boundary: bytearray


def finite_number(value):
    if value in (None, ""):
        return None
    result = float(value)
    return result if math.isfinite(result) else None


def median(values):
    valid = [v for v in values if v is not None and math.isfinite(v)]
    return statistics.median(valid) if valid else None


def ranks(values):
    """Average ranks, including ties; ties are not broken using the other variable."""
    order = sorted(range(len(values)), key=values.__getitem__)
    result = [0.0] * len(values)
    start = 0
    while start < len(order):
        end = start + 1
        while end < len(order) and values[order[end]] == values[order[start]]:
            end += 1
        rank = (start + end - 1) / 2
        for i in range(start, end):
            result[order[i]] = rank
        start = end
    return result


def spearman(first, second):
    if len(first) != len(second):
        raise ValueError("Rank arrays differ in length")
    paired = [(a, b) for a, b in zip(first, second) if math.isfinite(a) and math.isfinite(b)]
    if len(paired) < 2:
        return None
    a = ranks([v[0] for v in paired])
    b = ranks([v[1] for v in paired])
    mean = (len(paired) - 1) / 2
    covariance = sum((x - mean) * (y - mean) for x, y in zip(a, b))
    variance_a = sum((x - mean) ** 2 for x in a)
    variance_b = sum((x - mean) ** 2 for x in b)
    return covariance / math.sqrt(variance_a * variance_b) if variance_a and variance_b else None


def label(plane):
    return int(math.floor(plane + .5))


def fit_lookup(scenes, excluded, plane_count):
    """Training-only mean depth for each rounded category, with a training-only fallback."""
    sums = [0.0] * (plane_count + 1)
    counts = [0] * (plane_count + 1)
    for data in scenes:
        if data.scene == excluded:
            continue
        for depth, plane in zip(data.depth, data.plane):
            index = label(plane)
            if not 1 <= index <= plane_count:
                raise ValueError("Plane outside the recorded stack")
            sums[index] += depth
            counts[index] += 1
    total = sum(counts)
    if not total:
        return None
    constant = sum(sums) / total
    lookup = [constant if count == 0 else value / count for value, count in zip(sums, counts)]
    return lookup, constant, counts


def errors(expected, predicted, mask=None):
    if len(expected) != len(predicted):
        raise ValueError("Error arrays differ in length")
    if mask is not None and len(mask) != len(expected):
        raise ValueError("Mask differs in length")
    values = [abs(a - b) for i, (a, b) in enumerate(zip(expected, predicted))
              if (mask is None or mask[i]) and math.isfinite(a) and math.isfinite(b)]
    if not values:
        return None, None
    return sum(values) / len(values), math.sqrt(sum(v * v for v in values) / len(values))


def read_samples(path):
    scene, variant = path.name.removesuffix(".csv.gz").split("-", 1)
    result = Samples(scene, variant, array("I"), array("f"), array("f"), array("f"), bytearray())
    with gzip.open(path, "rt", encoding="utf-8", newline="") as stream:
        for row in csv.DictReader(stream):
            depth, plane, confidence = (float(row[key]) for key in ("depthM", "plane", "confidence"))
            if not all(math.isfinite(v) for v in (depth, plane, confidence)):
                raise ValueError(f"Non-finite sample: {path}")
            if not (.09999999 <= depth <= 4 and 1 <= plane <= 48 and 0 <= confidence <= 1):
                raise ValueError(f"Sample outside declared bounds: {path}")
            result.coordinates.append((int(row["y"]) << 16) | int(row["x"]))
            result.depth.append(depth)
            result.plane.append(plane)
            result.confidence.append(confidence)
            result.boundary.append(int(row["boundary"]))
    if not result.depth:
        raise ValueError(f"No depth samples: {path}")
    return result


def analyse_depth(directory, frame_counts):
    samples = [read_samples(path) for path in sorted((directory / "samples").glob("*.csv.gz"))]
    if not samples:
        return [], []
    reference = {}
    grouped = {}
    for data in samples:
        if data.scene in reference:
            first = reference[data.scene]
            if data.coordinates != first.coordinates or data.depth != first.depth or data.boundary != first.boundary:
                raise ValueError(f"Variants do not use identical reference support in {data.scene}")
        else:
            reference[data.scene] = data
        grouped.setdefault(data.variant, []).append(data)
    rows, lookups = [], []
    for variant, scenes in sorted(grouped.items()):
        if len(scenes) < 2:
            continue
        plane_count = max(frame_counts[data.scene] for data in scenes)
        for data in scenes:
            fitted = fit_lookup(scenes, data.scene, plane_count)
            lookup, constant, training_counts = fitted
            predicted = [lookup[label(p)] for p in data.plane]
            mae, rmse = errors(data.depth, predicted)
            constant_mae, constant_rmse = errors(data.depth, [constant] * len(data.depth))
            known = [value >= .1 for value in data.confidence]
            known_mae, known_rmse = errors(data.depth, predicted, known)
            edge_mae, edge_rmse = errors(data.depth, predicted, data.boundary)
            rows.append(dict(scene=data.scene, variant=variant, trainingScenes=len(scenes) - 1,
                             samples=len(data.depth), sampleKnownFraction=sum(known) / len(known),
                             signedIndexSpearman=spearman(data.plane, data.depth),
                             losoCategoricalMaeM=mae, losoCategoricalRmseM=rmse,
                             constantMaeM=constant_mae, constantRmseM=constant_rmse,
                             maeGainOverConstantM=constant_mae - mae,
                             knownMaeM=known_mae, knownRmseM=known_rmse,
                             boundaryMaeM=edge_mae, boundaryRmseM=edge_rmse))
            for index in range(1, plane_count + 1):
                lookups.append(dict(heldOutScene=data.scene, variant=variant, roundedPlane=index,
                                    trainingSamples=training_counts[index], meanDepthM=lookup[index],
                                    fallback=training_counts[index] == 0, trainingConstantM=constant))
    return rows, lookups


def read_csv(path):
    with path.open(encoding="utf-8", newline="") as stream:
        return list(csv.DictReader(stream))


def write_csv(path, rows):
    if not rows:
        path.write_text("", encoding="utf-8")
        return
    with path.open("w", encoding="utf-8", newline="") as stream:
        writer = csv.DictWriter(stream, fieldnames=list(rows[0]))
        writer.writeheader()
        writer.writerows(rows)


def analyse(directory, output=None):
    directory = Path(directory)
    output = Path(output) if output else directory / "analysis"
    output.mkdir(parents=True, exist_ok=True)
    metrics = read_csv(directory / "metrics.csv")
    trials = read_csv(directory / "trials.csv")
    if not metrics or not trials:
        raise ValueError("The replay has no completed scenes")
    frame_counts = {row["scene"]: int(row["frames"]) for row in metrics}
    depth_rows, lookups = analyse_depth(directory, frame_counts)
    depth_by_key = {(row["scene"], row["variant"]): row for row in depth_rows}
    trial_groups = {}
    for row in trials:
        trial_groups.setdefault((row["scene"], row["variant"]), []).append(row)
    combined = {}
    for row in metrics:
        key = row["scene"], row["variant"]
        group = trial_groups[key]
        values = {name: finite_number(value) for name, value in row.items()
                  if name not in {"scene", "variant", "sourceMetricsComparable", "sharpSha256", "refocusSha256"}}
        values.update(scene=row["scene"], variant=row["variant"], sourceMetricsComparable=row["sourceMetricsComparable"] == "true",
                      trialCount=len(group))
        for name in ("estimationNs", "renderNs", "totalNs", "allocatedBytes"):
            values[name] = median([finite_number(trial[name]) for trial in group])
        values.update(depth_by_key.get(key, {}))
        combined[key] = values
    ablation_count = 0
    for scene in frame_counts:
        box = next((r for r in metrics if r["scene"] == scene and r["variant"] == "EDGE_AWARE_BOX_RGB16"), None)
        edge = next((r for r in metrics if r["scene"] == scene and r["variant"] == "EDGE_AWARE"), None)
        if box and edge:
            if box["sharpSha256"] != edge["sharpSha256"]:
                raise ValueError("Rendering ablation changed the sharp source")
            # Identical samples are stronger evidence than equal aggregate depth scores.
            box_path = directory / "samples" / f"{scene}-EDGE_AWARE_BOX_RGB16.csv.gz"
            edge_path = directory / "samples" / f"{scene}-EDGE_AWARE.csv.gz"
            if box_path.exists() and edge_path.exists():
                a, b = read_samples(box_path), read_samples(edge_path)
                if a.plane != b.plane or a.confidence != b.confidence:
                    raise ValueError("Rendering ablation changed depth/confidence")
            ablation_count += 1
    variants = sorted({row["variant"] for row in metrics})
    summary = []
    numeric = ("estimationNs", "renderNs", "totalNs", "allocatedBytes", "workingBytes", "knownFraction",
               "planeBoundaryPrecision", "planeBoundaryRecall", "planeBoundaryF1", "sharpGradientRatio", "focusedGradientRatio",
               "boundaryReferenceMae", "boundaryEnvelopeExcess", "boundaryExcursionFraction", "fullReferenceMae",
               "losoCategoricalMaeM", "losoCategoricalRmseM", "constantMaeM", "maeGainOverConstantM", "signedIndexSpearman")
    for variant in variants:
        rows = [row for (scene, method), row in combined.items() if method == variant]
        result = dict(variant=variant, scenes=len(rows), sourceComparableScenes=sum(r["sourceMetricsComparable"] for r in rows),
                      registrationAdjustments=sum(r["registrationAdjustments"] for r in rows))
        for name in numeric:
            result[name] = median([row.get(name) for row in rows])
        result["depthCalibrationScenes"] = sum("losoCategoricalMaeM" in row for row in rows)
        summary.append(result)
    paired = []
    comparisons = ("planeBoundaryF1", "sharpGradientRatio", "focusedGradientRatio", "boundaryReferenceMae",
                   "boundaryEnvelopeExcess", "losoCategoricalMaeM")
    for (scene, variant), row in combined.items():
        if variant == "LEGACY_12_BOX":
            continue
        base = combined.get((scene, "LEGACY_12_BOX"))
        if not base:
            continue
        pair = dict(scene=scene, variant=variant, timeRatio=row["totalNs"] / base["totalNs"],
                    allocationRatio=row["allocatedBytes"] / base["allocatedBytes"] if row["allocatedBytes"] and base["allocatedBytes"] else None,
                    workingBytesRatio=row["workingBytes"] / base["workingBytes"])
        for name in comparisons:
            a, b = row.get(name), base.get(name)
            pair[name + "Delta"] = a - b if a is not None and b is not None else None
        paired.append(pair)
    report = dict(scenes=len(frame_counts), variants=summary, identicalRendererAblationScenes=ablation_count,
                  methodology={
                      "summary": "median of per-scene values; timings are medians of the scene's measured trials",
                      "depth": "LOSO categorical mean-depth lookup on other scenes; rounded index, no assumed focus-distance schedule",
                      "constant": "training-only mean depth on exactly the same sampled pixels",
                      "rank": "signed Spearman of raw stored index and depth; no sign flip or scene-dependent ordering",
                      "boundary": "permutation-invariant rounded-plane boundaries versus reference-depth jumps; see run.properties",
                      "memory": "same-thread allocation volume plus conservative analytical working buffers, not measured peak RSS",
                      "images": "source-image proxies omitted where registration changed the input coordinates",
                      "limitations": "development data; mDFF categories are not physical calibrated depth; public image proxies do not certify halo absence"})
    (output / "summary.json").write_text(json.dumps(report, indent=2, allow_nan=False) + "\n", encoding="utf-8")
    write_csv(output / "scene-metrics.csv", list(combined.values()))
    write_csv(output / "depth-metrics.csv", depth_rows)
    write_csv(output / "depth-lookups.csv", lookups)
    write_csv(output / "paired-vs-legacy.csv", paired)
    write_summary_markdown(output / "summary.md", report)
    return report


def formatted(value, factor=1, digits=3):
    return "—" if value is None else f"{value * factor:.{digits}f}"


def write_summary_markdown(path, report):
    lines = ["# Focus-plane replay", "", f"{report['scenes']} scenes. Medians over per-scene results.", "",
             "| Variant | Core ms | Render ms | Allocated MiB | Work buffers MiB | Known % | Boundary F1 | LOSO MAE m | Constant MAE m |",
             "|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|"]
    for row in report["variants"]:
        values = [row["variant"], formatted(row["totalNs"], 1e-6, 1), formatted(row["renderNs"], 1e-6, 1),
                  formatted(row["allocatedBytes"], 1 / 2**20, 2), formatted(row["workingBytes"], 1 / 2**20, 2),
                  formatted(row["knownFraction"], 100, 1), formatted(row["planeBoundaryF1"]),
                  formatted(row["losoCategoricalMaeM"]), formatted(row["constantMaeM"])]
        lines.append("| " + " | ".join(values) + " |")
    lines.extend(["", "| Variant | Sharp gradient ratio | Focused gradient ratio | Boundary reference MAE | Boundary envelope excess | Source-comparable scenes |",
                  "|---|---:|---:|---:|---:|---:|"])
    for row in report["variants"]:
        values = [row["variant"], formatted(row["sharpGradientRatio"]), formatted(row["focusedGradientRatio"]),
                  formatted(row["boundaryReferenceMae"]), formatted(row["boundaryEnvelopeExcess"]), str(row["sourceComparableScenes"])]
        lines.append("| " + " | ".join(values) + " |")
    lines.extend(["", "## Interpretation", ""])
    for value in report["methodology"].values():
        lines.extend(["- " + value + "."])
    lines.extend(["", f"The RGB16 box/depth-aware rendering ablation used identical sharp data and depth on {report['identicalRendererAblationScenes']} scenes.", ""])
    path.write_text("\n".join(lines), encoding="utf-8")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("run", type=Path, help="directory printed by FocusPlanesReplayTest")
    parser.add_argument("--output", type=Path, help="defaults to RUN/analysis")
    args = parser.parse_args()
    result = analyse(args.run, args.output)
    print(f"Analysed {result['scenes']} scenes; results in {(args.output or args.run / 'analysis').resolve()}")
