#!/usr/bin/env python3
"""Append coverage history rows and render the trend chart and delta."""
import csv
import sys
from pathlib import Path

from coverage_gate import covered_percent

FIELDS = ("date", "commit", "line_percent", "branch_percent")
TREND_POINTS = 30
USAGE = (
    "usage: scripts/coverage_history.py append <history.csv> <jacoco.csv> <date> <commit>\n"
    "       scripts/coverage_history.py trend <history.csv> [limit]\n"
    "       scripts/coverage_history.py delta <history.csv> <jacoco.csv>"
)


def read_rows(path):
    if not path.exists():
        return []
    with path.open(newline="", encoding="utf-8") as handle:
        return list(csv.DictReader(handle))


def append_row(path, date, commit, percents):
    rows = read_rows(path)
    rows.append(
        {
            "date": date,
            "commit": commit,
            "line_percent": f"{percents['LINE']:.2f}",
            "branch_percent": f"{percents['BRANCH']:.2f}",
        }
    )
    with path.open("w", newline="", encoding="utf-8") as handle:
        writer = csv.DictWriter(handle, fieldnames=FIELDS, lineterminator="\n")
        writer.writeheader()
        writer.writerows(rows)


def render_trend(rows, limit=TREND_POINTS):
    points = rows[-limit:]
    if not points:
        return []
    labels = ", ".join(f'"{row["date"]}"' for row in points)
    line_values = ", ".join(f"{float(row['line_percent']):.1f}" for row in points)
    branch_values = ", ".join(f"{float(row['branch_percent']):.1f}" for row in points)
    return [
        "```mermaid",
        "xychart-beta",
        '    title "Coverage trend (lines, branches)"',
        f"    x-axis [{labels}]",
        '    y-axis "Percent" 0 --> 100',
        f"    line [{line_values}]",
        f"    line [{branch_values}]",
        "```",
    ]


def render_delta(rows, percents):
    if not rows:
        return "No coverage history yet."
    latest = rows[-1]
    line_delta = percents["LINE"] - float(latest["line_percent"])
    branch_delta = percents["BRANCH"] - float(latest["branch_percent"])
    return (
        f"Delta vs main ({latest['commit'][:7]}, {latest['date']}): "
        f"lines {line_delta:+.1f} pp, branches {branch_delta:+.1f} pp"
    )


def render_history(rows, percents):
    if not rows:
        return ""
    lines = ["", "### Coverage trend", ""]
    lines += render_trend(rows)
    lines += ["", render_delta(rows, percents)]
    return "\n".join(lines) + "\n"


def main():
    args = sys.argv[1:]
    if len(args) == 5 and args[0] == "append":
        append_row(
            Path(args[1]), args[3], args[4], covered_percent(Path(args[2]))
        )
        return
    if len(args) in (2, 3) and args[0] == "trend":
        rows = read_rows(Path(args[1]))
        limit = int(args[2]) if len(args) == 3 else TREND_POINTS
        print("\n".join(render_trend(rows, limit)))
        return
    if len(args) == 3 and args[0] == "delta":
        rows = read_rows(Path(args[1]))
        print(render_delta(rows, covered_percent(Path(args[2]))))
        return
    raise SystemExit(USAGE)


if __name__ == "__main__":
    main()
