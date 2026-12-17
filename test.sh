#!/bin/sh
# Runs the Android-free JVM tests with plain javac/java (no JUnit or other deps).
set -eu

here=$(cd "$(dirname "$0")" && pwd)
cd "$here"

work=$(mktemp -d "${TMPDIR:-/tmp}/phone-router-test.XXXXXX")
trap "rm -rf '$work'" EXIT
mkdir -p "$work/classes"

core_sources=$(find app/src/dev/mbanucu/phonerouter/core -name '*.java' -type f | sort)
test_sources=$(find test -name '*.java' -type f | sort)

[ -n "$core_sources" ] || { echo "no core sources under app/src/dev/mbanucu/phonerouter/core" >&2; exit 1; }
[ -n "$test_sources" ] || { echo "no test sources under test/" >&2; exit 1; }

javac --release 17 -d "$work/classes" $core_sources $test_sources

classes=$(find test -name '*Test.java' -type f | sort | sed 's|^test/||; s|\.java$||; s|/|.|g')
[ -n "$classes" ] || { echo "no *Test.java classes under test/" >&2; exit 1; }

count=0
for cls in $classes; do
    echo "== $cls"
    java -cp "$work/classes" "$cls"
    count=$((count + 1))
done
echo "OK: $count test class(es) passed"
