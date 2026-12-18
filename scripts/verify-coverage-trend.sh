#!/bin/sh
# Checks coverage history appends, the trend chart and delta in the summary,
# and the workflow wiring for the coverage-history branch. Uses a deterministic
# JaCoCo fixture; the real report and coverage gate run in verify-coverage.sh.
set -eu

here=$(cd "$(dirname "$0")/.." && pwd)
cd "$here"

history=scripts/coverage_history.py
[ -f "$history" ] || {
    echo "FAIL: missing coverage history script: $history" >&2
    exit 1
}

work=$(mktemp -d "${TMPDIR:-/tmp}/phone-router-coverage-trend.XXXXXX")
trap "rm -rf '$work'" EXIT

cat > "$work/jacoco.csv" <<'CSV'
PACKAGE,CLASS,LINE_COVERED,LINE_MISSED,BRANCH_COVERED,BRANCH_MISSED,METHOD_COVERED,METHOD_MISSED,INSTRUCTION_COVERED,INSTRUCTION_MISSED
p,c,90,10,80,20,90,10,100,0
CSV

python3 "$history" append "$work/history.csv" "$work/jacoco.csv" 2026-12-17 abc1234def
python3 "$history" append "$work/history.csv" "$work/jacoco.csv" 2026-12-18 def5678abc

head -n 1 "$work/history.csv" | grep -qx 'date,commit,line_percent,branch_percent' || {
    echo "FAIL: history CSV header is wrong" >&2
    cat "$work/history.csv" >&2
    exit 1
}
rows=$(($(wc -l < "$work/history.csv") - 1))
[ "$rows" -eq 2 ] || {
    echo "FAIL: expected 2 history rows, got $rows" >&2
    cat "$work/history.csv" >&2
    exit 1
}
grep -q '^2026-12-18,def5678abc,' "$work/history.csv" || {
    echo "FAIL: appended row missing date/commit" >&2
    exit 1
}

python3 scripts/coverage_summary.py "$work/jacoco.csv" \
    --history "$work/history.csv" > "$work/summary.md"
grep -q '^xychart-beta$' "$work/summary.md" || {
    echo "FAIL: summary has no mermaid chart" >&2
    exit 1
}
grep -q 'Coverage trend' "$work/summary.md" || {
    echo "FAIL: summary has no coverage trend chart" >&2
    exit 1
}
lines=$(grep -c '^    line \[' "$work/summary.md" || true)
[ "$lines" -eq 2 ] || {
    echo "FAIL: trend chart should have 2 line series, got $lines" >&2
    cat "$work/summary.md" >&2
    exit 1
}
grep -q 'Delta vs main (def5678, 2026-12-18): lines ' "$work/summary.md" || {
    echo "FAIL: summary has no delta vs latest main" >&2
    cat "$work/summary.md" >&2
    exit 1
}

python3 - "$work/long.csv" <<'PYEOF'
import sys
from datetime import date, timedelta

with open(sys.argv[1], "w", encoding="utf-8", newline="") as handle:
    handle.write("date,commit,line_percent,branch_percent\n")
    start = date(2026, 11, 1)
    for offset in range(35):
        row_date = (start + timedelta(days=offset)).isoformat()
        handle.write(f"{row_date},commit{offset + 1:02d},80.00,70.00\n")
PYEOF
python3 "$history" trend "$work/long.csv" > "$work/trend.out"
labels=$(grep 'x-axis \[' "$work/trend.out" | sed 's/.*\[//; s/\].*//' | tr ',' '\n' | wc -l)
[ "$labels" -eq 30 ] || {
    echo "FAIL: trend chart should show last 30 points, got $labels" >&2
    cat "$work/trend.out" >&2
    exit 1
}

workflow=.github/workflows/build.yml
grep -q 'coverage-history' "$workflow" || {
    echo "FAIL: workflow does not use the coverage-history branch" >&2
    exit 1
}
grep -q 'contents: write' "$workflow" || {
    echo "FAIL: workflow has no contents: write permission for history push" >&2
    exit 1
}
grep -q "github.event_name == 'push'" "$workflow" || {
    echo "FAIL: history push is not limited to main pushes" >&2
    exit 1
}
grep -q 'refs/heads/main' "$workflow" || {
    echo "FAIL: history push is not limited to the main branch" >&2
    exit 1
}
grep -q -- '--history' "$workflow" || {
    echo "FAIL: workflow summary does not read coverage history" >&2
    exit 1
}

echo "PASS verify-coverage-trend"
