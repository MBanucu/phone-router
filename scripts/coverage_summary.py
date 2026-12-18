#!/usr/bin/env python3
"""Print a Markdown summary of a JaCoCo CSV report (report only, no gate)."""
import csv
import sys
from pathlib import Path

METRICS = (
    ("Lines", "LINE"),
    ("Branches", "BRANCH"),
    ("Methods", "METHOD"),
    ("Instructions", "INSTRUCTION"),
)


def empty_counts():
    return {key: [0, 0] for _, key in METRICS}


def add_row(counts, row):
    for _, key in METRICS:
        counts[key][0] += int(row[f"{key}_COVERED"])
        counts[key][1] += int(row[f"{key}_MISSED"])


def percent(covered, missed):
    total = covered + missed
    return 100.0 if total == 0 else 100.0 * covered / total


def load(path):
    totals = empty_counts()
    packages = {}
    with path.open(newline="", encoding="utf-8") as handle:
        for row in csv.DictReader(handle):
            add_row(totals, row)
            add_row(packages.setdefault(row["PACKAGE"], empty_counts()), row)
    return totals, packages


def render(totals, packages):
    lines = [
        "## Coverage (JaCoCo, report only)",
        "",
        "| Metric | Covered | Total | Percent |",
        "| --- | ---: | ---: | ---: |",
    ]
    for label, key in METRICS:
        covered, missed = totals[key]
        total = covered + missed
        pct = percent(covered, missed)
        lines.append(f"| {label} | {covered} | {total} | {pct:.1f}% |")
    lines += [
        "",
        "| Package | Line percent | Branch percent |",
        "| --- | ---: | ---: |",
    ]
    for name in sorted(packages):
        counts = packages[name]
        line_pct = percent(*counts["LINE"])
        branch_pct = percent(*counts["BRANCH"])
        lines.append(f"| {name} | {line_pct:.1f}% | {branch_pct:.1f}% |")
    return "\n".join(lines) + "\n"


def main():
    if len(sys.argv) != 2:
        raise SystemExit("usage: scripts/coverage_summary.py <jacoco.csv>")
    totals, packages = load(Path(sys.argv[1]))
    print(render(totals, packages), end="")


if __name__ == "__main__":
    main()
