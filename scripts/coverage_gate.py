#!/usr/bin/env python3
"""Fail when JaCoCo line or branch coverage is below the minimum percent."""
import csv
import sys
from pathlib import Path

# Ratchet: raise these thresholds as coverage improves.
MIN_LINE_PERCENT = 85.0
MIN_BRANCH_PERCENT = 70.0
REQUIRED_COLUMNS = (
    "LINE_COVERED",
    "LINE_MISSED",
    "BRANCH_COVERED",
    "BRANCH_MISSED",
)
METRICS = (("LINE", "line"), ("BRANCH", "branch"))


class CoverageReportError(ValueError):
    """Raised when a JaCoCo CSV report is missing or malformed."""


def parse_count(row, column, path, line_number):
    raw = row.get(column)
    if raw is None or raw.strip() == "":
        raise CoverageReportError(
            f"{path}:{line_number}: missing {column} value"
        )
    try:
        value = int(raw)
    except ValueError as error:
        raise CoverageReportError(
            f"{path}:{line_number}: {column} is not an integer: {raw!r}"
        ) from error
    if value < 0:
        raise CoverageReportError(
            f"{path}:{line_number}: negative {column} count: {value}"
        )
    return value


def covered_percent(csv_path):
    path = Path(csv_path)
    try:
        handle = path.open(newline="", encoding="utf-8")
    except OSError as error:
        raise CoverageReportError(f"cannot read coverage CSV {path}: {error}") from error
    totals = {key: [0, 0] for key, _ in METRICS}
    with handle:
        reader = csv.DictReader(handle)
        if reader.fieldnames is None:
            raise CoverageReportError(f"{path}: empty CSV (missing header)")
        missing = [column for column in REQUIRED_COLUMNS if column not in reader.fieldnames]
        if missing:
            raise CoverageReportError(
                f"{path}: missing required column(s): {', '.join(missing)}"
            )
        row_count = 0
        for line_number, row in enumerate(reader, start=2):
            if None in row:
                raise CoverageReportError(
                    f"{path}:{line_number}: too many CSV columns"
                )
            row_count += 1
            for key, _ in METRICS:
                covered = parse_count(row, f"{key}_COVERED", path, line_number)
                missed = parse_count(row, f"{key}_MISSED", path, line_number)
                totals[key][0] += covered
                totals[key][1] += missed
    if row_count == 0:
        raise CoverageReportError(f"{path}: no coverage data rows")
    result = {}
    for key, label in METRICS:
        covered, missed = totals[key]
        total = covered + missed
        if total <= 0:
            raise CoverageReportError(f"{path}: no {label} counters to evaluate")
        result[key] = 100.0 * covered / total
    return result


def failure(percent, minimum, label):
    if percent >= minimum:
        return None
    return f"FAIL: {label} coverage {percent:.1f}% < {minimum:.1f}%"


def main():
    if len(sys.argv) != 2:
        raise SystemExit("usage: scripts/coverage_gate.py <jacoco.csv>")
    try:
        percents = covered_percent(Path(sys.argv[1]))
    except CoverageReportError as error:
        print(f"FAIL: {error}", file=sys.stderr)
        raise SystemExit(1)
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
