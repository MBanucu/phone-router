#!/bin/sh
# Runs ./test.sh and checks that the JaCoCo coverage report and summary exist.
# Coverage is report-only: no threshold gate.
set -eu

here=$(cd "$(dirname "$0")/.." && pwd)
cd "$here"

rm -rf out/coverage
./test.sh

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
echo "PASS verify-coverage"
