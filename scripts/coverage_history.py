#!/usr/bin/env python3
"""Append coverage history rows and render the trend chart and delta."""
import csv
import math
import os
import re
import sys
import tempfile
from datetime import date
from pathlib import Path

from coverage_gate import CoverageReportError, covered_percent

FIELDS = ("date", "commit", "line_percent", "branch_percent")
DATE = re.compile(r"^\d{4}-\d{2}-\d{2}$")
LABEL_COMMIT_LENGTH = 7
USAGE = (
    "usage: scripts/coverage_history.py append <history.csv> <jacoco.csv> <date> <commit>\n"
    "       scripts/coverage_history.py trend <history.csv> [limit]\n"
    "       scripts/coverage_history.py delta <history.csv> <jacoco.csv>"
)


class HistoryError(ValueError):
    """Raised when history input or an existing history file is malformed."""


def require_date(value, label="date"):
    if not DATE.match(value):
        raise HistoryError(f"{label}: invalid date {value!r}; expected YYYY-MM-DD")
    try:
        date.fromisoformat(value)
    except ValueError as error:
        raise HistoryError(f"{label}: invalid date {value!r}") from error
    return value


def require_percent(value, field):
    try:
        number = float(value)
    except (TypeError, ValueError) as error:
        raise HistoryError(f"{field}: not a percentage: {value!r}") from error
    if not math.isfinite(number) or number < 0.0 or number > 100.0:
        raise HistoryError(f"{field}: percent out of range 0-100: {value!r}")
    return number


def validate_row(row, line_number):
    if None in row or any(row.get(field) is None for field in FIELDS):
        raise HistoryError(f"line {line_number}: malformed history row")
    require_date(row["date"], f"line {line_number} date")
    commit = row["commit"]
    if not commit or any(ord(character) < 32 for character in commit):
        raise HistoryError(f"line {line_number}: commit must be non-blank text")
    require_percent(row["line_percent"], f"line {line_number} line_percent")
    require_percent(row["branch_percent"], f"line {line_number} branch_percent")
    return {field: row[field] for field in FIELDS}


def read_rows(path):
    path = Path(path)
    if not path.exists():
        return []
    try:
        handle = path.open(newline="", encoding="utf-8")
    except OSError as error:
        raise HistoryError(f"cannot read history {path}: {error}") from error
    rows = []
    with handle:
        reader = csv.DictReader(handle)
        if reader.fieldnames != list(FIELDS):
            raise HistoryError(
                f"{path}: expected header {','.join(FIELDS)}, got "
                f"{','.join(reader.fieldnames or [])}"
            )
        for line_number, row in enumerate(reader, start=2):
            rows.append(validate_row(row, line_number))
    return rows


def dedupe_rows(rows):
    by_commit = {}
    order = []
    for row in rows:
        commit = row["commit"]
        if commit not in by_commit:
            order.append(commit)
        by_commit[commit] = row
    return [by_commit[commit] for commit in order]


def write_rows_atomic(path, rows):
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    descriptor, temporary = tempfile.mkstemp(
        prefix=f".{path.name}.", suffix=".tmp", dir=path.parent
    )
    try:
        with os.fdopen(descriptor, "w", newline="", encoding="utf-8") as handle:
            writer = csv.DictWriter(handle, fieldnames=FIELDS, lineterminator="\n")
            writer.writeheader()
            writer.writerows(rows)
            handle.flush()
            os.fsync(handle.fileno())
        os.replace(temporary, path)
    except BaseException:
        try:
            os.unlink(temporary)
        except OSError:
            pass
        raise


def append_row(path, date_text, commit, percents):
    require_date(date_text)
    if not commit or any(ord(character) < 32 for character in commit):
        raise HistoryError("commit must be non-blank text")
    line_percent = require_percent(percents["LINE"], "line coverage")
    branch_percent = require_percent(percents["BRANCH"], "branch coverage")
    row = {
        "date": date_text,
        "commit": commit,
        "line_percent": f"{line_percent:.2f}",
        "branch_percent": f"{branch_percent:.2f}",
    }
    rows = read_rows(path)
    rows = dedupe_rows(rows + [row])
    write_rows_atomic(path, rows)


def point_label(row):
    commit = row["commit"][:LABEL_COMMIT_LENGTH]
    return f"{row['date']} {commit}"


def axis_bounds(points):
    values = [
        float(row[field])
        for row in points
        for field in ("line_percent", "branch_percent")
    ]
    low = max(0, int(math.floor(min(values) / 5.0)) * 5 - 5)
    high = min(100, int(math.ceil(max(values) / 5.0)) * 5 + 5)
    if high <= low:
        high = min(100, low + 10)
        low = max(0, high - 10)
    return low, high


def render_trend(rows, limit=None):
    if limit is not None and limit < 1:
        raise HistoryError(f"limit must be at least 1: {limit}")
    points = rows if limit is None else rows[-limit:]
    if not points:
        return []
    labels = ", ".join(f'"{point_label(row)}"' for row in points)
    line_values = ", ".join(f"{float(row['line_percent']):.1f}" for row in points)
    branch_values = ", ".join(f"{float(row['branch_percent']):.1f}" for row in points)
    low, high = axis_bounds(points)
    return [
        "```mermaid",
        "xychart-beta",
        '    title "Coverage trend (lines, branches)"',
        f"    x-axis [{labels}]",
        f'    y-axis "Percent" {low} --> {high}',
        f"    line [{line_values}]",
        f"    line [{branch_values}]",
        "```",
        "",
    ] + render_history_table(points)


def table_cell(value):
    return str(value).replace("|", "\\|")


def render_history_table(rows):
    lines = [
        "| Date | Commit | Line percent | Branch percent |",
        "| --- | --- | ---: | ---: |",
    ]
    for row in rows:
        lines.append(
            f"| {table_cell(row['date'])} | {table_cell(row['commit'][:LABEL_COMMIT_LENGTH])} "
            f"| {float(row['line_percent']):.1f}% | {float(row['branch_percent']):.1f}% |"
        )
    return lines


def render_delta(rows, percents, current_commit=None):
    candidates = [
        row for row in rows if current_commit is None or row["commit"] != current_commit
    ]
    if not candidates:
        return "No previous coverage history yet."
    latest = candidates[-1]
    line_delta = percents["LINE"] - float(latest["line_percent"])
    branch_delta = percents["BRANCH"] - float(latest["branch_percent"])
    return (
        f"Delta vs main ({latest['commit'][:7]}, {latest['date']}): "
        f"lines {line_delta:+.1f} pp, branches {branch_delta:+.1f} pp"
    )


def render_history(rows, percents, current_commit=None):
    if not rows:
        return ""
    lines = ["", "### Coverage trend", ""]
    lines += render_trend(rows)
    lines += ["", render_delta(rows, percents, current_commit)]
    return "\n".join(lines) + "\n"


def main():
    args = sys.argv[1:]
    try:
        if len(args) == 5 and args[0] == "append":
            percents = covered_percent(Path(args[2]))
            append_row(Path(args[1]), args[3], args[4], percents)
            return
        if len(args) in (2, 3) and args[0] == "trend":
            rows = read_rows(Path(args[1]))
            limit = int(args[2]) if len(args) == 3 else None
            print("\n".join(render_trend(rows, limit)))
            return
        if len(args) == 3 and args[0] == "delta":
            rows = read_rows(Path(args[1]))
            print(render_delta(rows, covered_percent(Path(args[2]))))
            return
        raise SystemExit(USAGE)
    except (CoverageReportError, HistoryError, OSError, ValueError) as error:
        print(f"FAIL: coverage history: {error}", file=sys.stderr)
        raise SystemExit(1)


if __name__ == "__main__":
    main()
