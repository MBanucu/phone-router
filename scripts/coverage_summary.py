#!/usr/bin/env python3
"""Print a Markdown summary of a JaCoCo CSV report with a mermaid chart."""
import csv
import sys
from pathlib import Path

import coverage_history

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
        "## Coverage (JaCoCo)",
        "",
        "| Metric | Covered | Total | Percent |",
        "| --- | ---: | ---: | ---: |",
    ]
    for label, key in METRICS:
        covered, missed = totals[key]
        total = covered + missed
        pct = percent(covered, missed)
        lines.append(f"| {label} | {covered} | {total} | {pct:.1f}% |")
    line_pct = percent(*totals["LINE"])
    branch_pct = percent(*totals["BRANCH"])
    method_pct = percent(*totals["METHOD"])
    lines += [
        "",
        "```mermaid",
        "xychart-beta",
        '    title "Coverage by metric"',
        "    x-axis [Lines, Branches, Methods]",
        '    y-axis "Percent" 0 --> 100',
        f"    bar [{line_pct:.1f}, {branch_pct:.1f}, {method_pct:.1f}]",
        "```",
        "",
        "| Package | Line percent | Branch percent | Method percent |",
        "| --- | ---: | ---: | ---: |",
    ]
    for name in sorted(packages):
        counts = packages[name]
        line_pct = percent(*counts["LINE"])
        branch_pct = percent(*counts["BRANCH"])
        method_pct = percent(*counts["METHOD"])
        lines.append(
            f"| {name} | {line_pct:.1f}% | {branch_pct:.1f}% | {method_pct:.1f}% |"
        )
    return "\n".join(lines) + "\n"


def parse_args(argv):
    usage = (
        "usage: scripts/coverage_summary.py <jacoco.csv> "
        "[--history <history.csv>] [--current-commit <commit>]"
    )
    if not argv:
        raise SystemExit(usage)
    jacoco = Path(argv[0])
    history = None
    current_commit = None
    rest = argv[1:]
    while rest:
        if len(rest) < 2:
            raise SystemExit(usage)
        option, value = rest[0], rest[1]
        if option == "--history" and history is None:
            history = Path(value)
        elif option == "--current-commit" and current_commit is None:
            if not value or any(ord(character) < 32 for character in value):
                raise SystemExit("--current-commit must be non-blank text")
            current_commit = value
        else:
            raise SystemExit(usage)
        rest = rest[2:]
    return jacoco, history, current_commit


def main():
    jacoco, history, current_commit = parse_args(sys.argv[1:])
    totals, packages = load(jacoco)
    text = render(totals, packages)
    if history is not None:
        percents = {
            "LINE": percent(*totals["LINE"]),
            "BRANCH": percent(*totals["BRANCH"]),
        }
        text += coverage_history.render_history(
            coverage_history.read_rows(history), percents, current_commit
        )
    print(text, end="")


if __name__ == "__main__":
    main()
