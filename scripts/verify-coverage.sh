#!/bin/sh
# Runs ./test.sh, checks the JaCoCo coverage artifacts, and checks that the
# coverage gate passes the real report and rejects low coverage.
set -eu

here=$(cd "$(dirname "$0")/.." && pwd)
cd "$here"

rm -rf out/coverage
./test.sh --coverage

for artifact in \
    out/coverage/jacoco.exec \
    out/coverage/jacoco.csv \
    out/coverage/jacoco.xml \
    out/coverage/summary.md \
    out/coverage/html/index.html; do
    [ -s "$artifact" ] || {
        echo "FAIL: missing coverage artifact: $artifact" >&2
        exit 1
    }
done
grep -q '^| Lines ' out/coverage/summary.md || {
    echo "FAIL: coverage summary has no Lines row" >&2
    exit 1
}
grep -q '^| Branches ' out/coverage/summary.md || {
    echo "FAIL: coverage summary has no Branches row" >&2
    exit 1
}
grep -q '^| Package | Line percent | Branch percent | Method percent |' out/coverage/summary.md || {
    echo "FAIL: coverage summary has no per-package method column" >&2
    exit 1
}
grep -q '^```mermaid$' out/coverage/summary.md || {
    echo "FAIL: coverage summary has no mermaid chart" >&2
    exit 1
}
grep -q '^xychart-beta$' out/coverage/summary.md || {
    echo "FAIL: coverage summary has no mermaid bar chart" >&2
    exit 1
}

gate=scripts/coverage_gate.py
[ -f "$gate" ] || {
    echo "FAIL: missing coverage gate: $gate" >&2
    exit 1
}

python3 "$gate" out/coverage/jacoco.csv

work=$(mktemp -d "${TMPDIR:-/tmp}/phone-router-coverage-gate.XXXXXX")
trap "rm -rf '$work'" EXIT
cat > "$work/low.csv" <<'CSV'
PACKAGE,CLASS,LINE_COVERED,LINE_MISSED,BRANCH_COVERED,BRANCH_MISSED
p,c,10,90,10,90
CSV
if python3 "$gate" "$work/low.csv" >"$work/low.out" 2>&1; then
    echo "FAIL: coverage gate accepted low coverage" >&2
    exit 1
fi
for metric in line branch; do
    grep -q "FAIL: $metric coverage" "$work/low.out" || {
        echo "FAIL: coverage gate did not report low $metric coverage" >&2
        exit 1
    }
done

echo "PASS verify-coverage"
