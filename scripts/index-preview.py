"""Read paired first-index Debug logs from one boot of the dedicated benchmark AVD."""
import argparse
import csv
import re
import sys
from pathlib import Path


def parse_trial(root, expected_rows):
    launch = root.with_suffix(".start").read_text().splitlines()
    totals = [int(s.split()[1]) for s in launch if s.startswith("TotalTime:")]
    if "Status: ok" not in launch or "LaunchState: COLD" not in launch or len(totals) != 1:
        raise ValueError(f"{root}: expected one successful cold launch")

    # adb logcat -d --pid=P -s IndexPerf:I, default threadtime format.
    events = []
    for line in root.with_suffix(".log").read_text().splitlines():
        if "IndexPerf:" in line:
            events.append((line.split()[2], dict(re.findall(r"(\w+)=(\w+)", line))))
    builds = [(pid, event) for pid, event in events if event.get("source") == "store"]
    if len(builds) != 1:
        raise ValueError(f"{root}: expected one complete build")
    pid, build = builds[0]
    if [int(build[k]) for k in ("queries", "rows", "resumed", "total")] != [2, expected_rows, 0, expected_rows]:
        raise ValueError(f"{root}: unexpected scan, resume or row count")

    # A recycled PID can also match a much earlier launch. This fixture must
    # display a preview during the build. Reject missing or ambiguous markers.
    end = int(build["committedAt"])
    start = end - int(build["elapsedMs"])
    previews = [event for process, event in events
                if process == pid and "coverMs" in event and start <= int(event["at"]) <= end]
    if len(previews) != 1:
        raise ValueError(f"{root}: expected one cover during the measured build")
    cover = previews[0]
    origin = int(cover["at"]) - int(cover["coverMs"])
    if origin > start or int(cover["processMs"]) < int(cover["coverMs"]):
        raise ValueError(f"{root}: inconsistent launch and build timestamps")
    return dict(totalTimeMs=totals[0], coverMs=cover["coverMs"], processMs=cover["processMs"],
                buildAt=start - origin, publishedAt=end - origin,
                **{k: build[k] for k in ("queries", "rows", "resumed", "reconcileMs",
                                         "readAndPreviewMs", "stageMs", "publishMs", "elapsedMs")})


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path, help="pairs of first-{old,new}-N.start and .log files")
    parser.add_argument("--pairs", type=int, default=20)
    parser.add_argument("--rows", type=int, default=100160)
    args = parser.parse_args()
    if args.pairs <= 0 or args.rows <= 0:
        parser.error("pairs and rows must be positive")
    trials = []
    for iteration in range(1, args.pairs + 1):
        for apk in ("old", "new"):
            root = args.directory / f"first-{apk}-{iteration}"
            trials.append(dict(iteration=iteration, apk=apk, **parse_trial(root, args.rows)))
    output = csv.DictWriter(sys.stdout, fieldnames=trials[0].keys(), lineterminator="\n")
    output.writeheader()
    output.writerows(trials)


if __name__ == "__main__":
    main()
