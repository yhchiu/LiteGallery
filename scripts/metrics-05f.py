"""Fail closed on missing traces or incomplete samples. Print numeric summaries only."""
import csv
import json
import math
from pathlib import Path
import statistics
import sys


def require(condition, message):
    if not condition:
        raise ValueError(message)


def report(name, values, count):
    require(len(values) == count and count > 0, f"{name}: incomplete measurements")
    require(all(math.isfinite(v) and v > 0 for v in values), f"{name}: invalid measurement")
    p95 = sorted(values)[math.ceil(count * 0.95) - 1]
    print(f"{name} n={count} median={statistics.median(values):.3f} p95={p95:.3f}")


def summarize(path, rounds):
    if path.name == "samples.csv":
        with path.open() as f:
            rows = [list(map(int, row)) for row in csv.reader(f)]
        require(all(len(row) == 5 for row in rows), "wrong sample width")
        require([row[0] for row in rows] == list(range(rounds + 1)), "missing sample or warmup")
        for col, label in enumerate(("coldMs", "totalPssKiB", "javaPssKiB", "nativePssKiB"), 1):
            report(label, [row[col] for row in rows[1:]], rounds)
        return

    case = path.stem
    data, = json.loads(path.read_text())["benchmarks"]
    require(data["name"] == case, "unexpected benchmark")
    metrics = data["metrics"]
    if case in ("shortScroll", "longScroll"):
        frames = data["sampledMetrics"]["frameDurationCpuMs"]["runs"]
        require(len(frames) == rounds, "missing scroll iteration")
        for q in (95, 99):
            report(f"{case}FrameCpuP{q}Ms", [
                sorted(row)[math.ceil(len(row) * q / 100) - 1] for row in frames
            ], rounds)
    elif case == "cold":
        report("timeToInitialDisplayMs", metrics["timeToInitialDisplayMs"]["runs"], rounds)
    else:
        index = case == "firstIndex"
        require(index or case in ("images", "videos"), "unknown case")
        count = 1 if index else rounds
        for name in (["GalleryIndex"] if index else ["GalleryBatch", "GalleryThumbnail"]):
            require(metrics[name + "Count"]["runs"] == [1] * count, f"{name}: missing or repeated span")
            report(case + name + "Ms", metrics[name + "SumMs"]["runs"], count)


if __name__ == "__main__":
    summarize(Path(sys.argv[1]), int(sys.argv[2]))
