#!/bin/sh
# Runs the Android-free JVM tests with plain javac/java (no JUnit or other deps).
# Measures coverage with the pinned JaCoCo agent, writes a report under
# out/coverage, and fails when line < 85% or branch < 70%.
set -eu

here=$(cd "$(dirname "$0")" && pwd)
cd "$here"

jacoco_version=0.8.16
jacoco_cache=${XDG_CACHE_HOME:-$HOME/.cache}/phone-router
jacoco_agent=$jacoco_cache/org.jacoco.agent-$jacoco_version-runtime.jar
jacoco_cli=$jacoco_cache/org.jacoco.cli-$jacoco_version-nodeps.jar

fetch_jar() {
    jar=$1
    url=$2
    sha256=$3
    if [ ! -f "$jar" ]; then
        curl -fsSL --retry 3 --retry-delay 2 --retry-connrefused -o "$jar.tmp" "$url"
        mv "$jar.tmp" "$jar"
    fi
    echo "$sha256  $jar" | sha256sum -c - >/dev/null || {
        echo "error: JaCoCo jar checksum mismatch: $jar" >&2
        exit 1
    }
}

mkdir -p "$jacoco_cache"
fetch_jar "$jacoco_agent" \
    "https://repo1.maven.org/maven2/org/jacoco/org.jacoco.agent/$jacoco_version/org.jacoco.agent-$jacoco_version-runtime.jar" \
    37ae2f374ad77e85c59c6e5b46565226c3ac3cb460ac19de0bcb844ac2f43e33
fetch_jar "$jacoco_cli" \
    "https://repo1.maven.org/maven2/org/jacoco/org.jacoco.cli/$jacoco_version/org.jacoco.cli-$jacoco_version-nodeps.jar" \
    1f2a806225623fbd9f53d1ee0e42a6975323de0adebe01c12fc464ed147d756a

work=$(mktemp -d "${TMPDIR:-/tmp}/phone-router-test.XXXXXX")
trap "rm -rf '$work'" EXIT
mkdir -p "$work/core-classes" "$work/test-classes"

core_sources=$(find app/src/dev/mbanucu/phonerouter/core -name '*.java' -type f | sort)
test_sources=$(find test -name '*.java' -type f | sort)

[ -n "$core_sources" ] || { echo "no core sources under app/src/dev/mbanucu/phonerouter/core" >&2; exit 1; }
[ -n "$test_sources" ] || { echo "no test sources under test/" >&2; exit 1; }

javac --release 17 -d "$work/core-classes" $core_sources
javac --release 17 -cp "$work/core-classes" -d "$work/test-classes" $test_sources

classes=$(find test -name '*Test.java' -type f | sort | sed 's|^test/||; s|\.java$||; s|/|.|g')
[ -n "$classes" ] || { echo "no *Test.java classes under test/" >&2; exit 1; }

coverage=out/coverage
rm -rf "$coverage"
mkdir -p "$coverage"
exec_file=$coverage/jacoco.exec

count=0
for cls in $classes; do
    echo "== $cls"
    java -javaagent:"$jacoco_agent=destfile=$exec_file,append=true" \
        -cp "$work/core-classes:$work/test-classes" "$cls"
    count=$((count + 1))
done

java -jar "$jacoco_cli" report "$exec_file" \
    --classfiles "$work/core-classes" \
    --sourcefiles app/src \
    --html "$coverage/html" \
    --xml "$coverage/jacoco.xml" \
    --csv "$coverage/jacoco.csv" >/dev/null

python3 scripts/coverage_summary.py "$coverage/jacoco.csv" | tee "$coverage/summary.md"
python3 scripts/coverage_gate.py "$coverage/jacoco.csv"
echo "OK: $count test class(es) passed"
