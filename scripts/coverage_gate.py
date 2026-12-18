#!/usr/bin/env python3
"""Fail when JaCoCo line or branch coverage is below the minimum percent."""
import csv
import sys
from pathlib import Path

# Ratchet: raise these thresholds as coverage improves.
MIN_LINE_PERCENT = 85.0
MIN_BRANCH_PERCENT = 70.0


def covered_percent(csv_path):
    totals = {"LINE": [0, 0], "BRANCH": [0, 0]}
    with csv_path.open(newline="", encoding="utf-8") as handle:
        for row in csv.DictReader(handle):
            for key in totals:
                totals[key][0] += int(row[f"{key}_COVERED"])
                totals[key][1] += int(row[f"{key}_MISSED"])
    result = {}
    for key, (covered, missed) in totals.items():
        total = covered + missed
        result[key] = 100.0 if total == 0 else 100.0 * covered / total
    return result


def failure(percent, minimum, label):
    if percent >= minimum:
        return None
    return f"FAIL: {label} coverage {percent:.1f}% < {minimum:.1f}%"


def main():
    if len(sys.argv) != 2:
        raise SystemExit("usage: scripts/coverage_gate.py <jacoco.csv>")
    percents = covered_percent(Path(sys.argv[1]))
    failures = [
        failure(percents["LINE"], MIN_LINE_PERCENT, "line"),
        failure(percents["BRANCH"], MIN_BRANCH_PERCENT, "branch"),
    ]
    failures = [message for message in failures if message]
    if failures:
        for message in failures:
            print(message, file=sys.stderr)
        raise SystemExit(1)
    print(
        f"coverage gate: OK (lines {percents['LINE']:.1f}% >= {MIN_LINE_PERCENT:.1f}%, "
        f"branches {percents['BRANCH']:.1f}% >= {MIN_BRANCH_PERCENT:.1f}%)"
    )


if __name__ == "__main__":
    main()
