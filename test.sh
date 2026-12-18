#!/bin/sh
# Runs the Android-free JVM tests with plain javac/java (no JUnit or other deps).
# Local default: fast single-JVM run without coverage. --coverage (or CI=true)
# measures coverage with the pinned JaCoCo agent, writes a report under
# out/coverage, and fails when line < 85% or branch < 70%.
set -eu

here=$(cd "$(dirname "$0")" && pwd)
cd "$here"

usage() {
    cat <<'EOF'
usage: ./test.sh [options]
  --fast              skip JaCoCo agent, report, summary and coverage gate
  --coverage          run full suite with coverage report and gate (CI default)
  --only <pattern>    run matching classes/packages/globs (repeatable)
  --affected          run tests mapped from git diff against origin/main or main
  --parallel [N]      run N single-JVM shards (default: CPU count)
  -j, --jobs <N>      run N single-JVM shards
  -h, --help          show this help
EOF
}

work=$(mktemp -d "${TMPDIR:-/tmp}/phone-router-test.XXXXXX")
trap 'rm -rf "$work"' EXIT
only_file=$work/only.txt
: > "$only_file"

coverage_flag=0
fast_flag=0
affected=0
parallel_jobs=1

while [ "$#" -gt 0 ]; do
    case "$1" in
        --fast)
            fast_flag=1
            shift
            ;;
        --coverage)
            coverage_flag=1
            shift
            ;;
        --only)
            [ "$#" -ge 2 ] || {
                usage >&2
                echo "error: --only requires a pattern" >&2
                exit 2
            }
            [ -n "$2" ] || {
                usage >&2
                echo "error: --only requires a non-empty pattern" >&2
                exit 2
            }
            printf '%s\n' "$2" >> "$only_file"
            shift 2
            ;;
        --only=*)
            pattern=${1#--only=}
            [ -n "$pattern" ] || {
                usage >&2
                echo "error: --only requires a non-empty pattern" >&2
                exit 2
            }
            printf '%s\n' "$pattern" >> "$only_file"
            shift
            ;;
        --affected)
            affected=1
            shift
            ;;
        --parallel)
            shift
            if [ "$#" -gt 0 ]; then
                case "$1" in
                    ''|*[!0-9]*)
                        parallel_jobs=$(nproc 2>/dev/null || getconf _NPROCESSORS_ONLN 2>/dev/null || echo 4)
                        ;;
                    *)
                        parallel_jobs=$1
                        shift
                        ;;
                esac
            else
                parallel_jobs=$(nproc 2>/dev/null || getconf _NPROCESSORS_ONLN 2>/dev/null || echo 4)
            fi
            ;;
        --parallel=*)
            parallel_jobs=${1#--parallel=}
            shift
            ;;
        --jobs|-j)
            [ "$#" -ge 2 ] || {
                usage >&2
                echo "error: $1 requires a shard count" >&2
                exit 2
            }
            parallel_jobs=$2
            shift 2
            ;;
        --jobs=*)
            parallel_jobs=${1#--jobs=}
            shift
            ;;
        -h|--help)
            usage
            exit 0
            ;;
        *)
            usage >&2
            echo "error: unknown argument: $1" >&2
            exit 2
            ;;
    esac
done

if [ "$fast_flag" -eq 1 ] && [ "$coverage_flag" -eq 1 ]; then
    echo "error: cannot combine --fast and --coverage" >&2
    exit 2
fi
if [ -s "$only_file" ] && [ "$affected" -eq 1 ]; then
    echo "error: cannot combine --only and --affected" >&2
    exit 2
fi

case "$parallel_jobs" in
    ''|*[!0-9]*)
        echo "error: --parallel expects a positive integer shard count" >&2
        exit 2
        ;;
esac
if [ "$parallel_jobs" -lt 1 ] || [ "$parallel_jobs" -gt 64 ]; then
    echo "error: --parallel expects a shard count between 1 and 64" >&2
    exit 2
fi

if [ "$fast_flag" -eq 1 ]; then
    coverage_enabled=0
elif [ "$coverage_flag" -eq 1 ]; then
    coverage_enabled=1
elif [ -n "${CI:-}" ] && [ "${CI:-}" != "false" ] && [ "${CI:-}" != "0" ]; then
    coverage_enabled=1
else
    coverage_enabled=0
fi

partial=0
if [ -s "$only_file" ] || [ "$affected" -eq 1 ]; then
    partial=1
fi
if [ "$coverage_enabled" -eq 1 ] && [ "$partial" -eq 1 ]; then
    echo "error: coverage is incompatible with --only/--affected; use --fast" >&2
    exit 2
fi

set -- --test-root test --repo "$here"
if [ -s "$only_file" ]; then
    set -- "$@" --only-file "$only_file"
fi
if [ "$affected" -eq 1 ]; then
    set -- "$@" --affected
fi
classes=$(python3 scripts/test_selector.py "$@")
[ -n "$classes" ] || {
    echo "error: no test classes selected" >&2
    exit 1
}
count=$(printf '%s\n' "$classes" | wc -l | tr -d ' ')

python3 scripts/test_isolation_audit.py test
python3 scripts/test_compile.py "$here" "$here/out/test-cache"

cache_dir=$here/out/test-cache
core_classes=$cache_dir/core-classes
test_classes=$cache_dir/test-classes
classpath=$core_classes:$test_classes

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

coverage=out/coverage
exec_file=$coverage/jacoco.exec
if [ "$coverage_enabled" -eq 1 ]; then
    mkdir -p "$jacoco_cache"
    fetch_jar "$jacoco_agent" \
        "https://repo1.maven.org/maven2/org/jacoco/org.jacoco.agent/$jacoco_version/org.jacoco.agent-$jacoco_version-runtime.jar" \
        37ae2f374ad77e85c59c6e5b46565226c3ac3cb460ac19de0bcb844ac2f43e33
    fetch_jar "$jacoco_cli" \
        "https://repo1.maven.org/maven2/org/jacoco/org.jacoco.cli/$jacoco_version/org.jacoco.cli-$jacoco_version-nodeps.jar" \
        1f2a806225623fbd9f53d1ee0e42a6975323de0adebe01c12fc464ed147d756a
    rm -rf "$coverage"
    mkdir -p "$coverage"
fi

if [ "$parallel_jobs" -eq 1 ]; then
    if [ "$coverage_enabled" -eq 1 ]; then
        java -javaagent:"$jacoco_agent=destfile=$exec_file,append=false" \
            -cp "$classpath" dev.mbanucu.phonerouter.TestRunner $classes
    else
        java -cp "$classpath" dev.mbanucu.phonerouter.TestRunner $classes
    fi
else
    index=0
    for cls in $classes; do
        shard=$((index % parallel_jobs))
        printf '%s\n' "$cls" >> "$work/shard-$shard.txt"
        index=$((index + 1))
    done
    pids=""
    shard=0
    while [ "$shard" -lt "$parallel_jobs" ]; do
        list_file=$work/shard-$shard.txt
        if [ -s "$list_file" ]; then
            shard_classes=$(tr '\n' ' ' < "$list_file")
            log=$work/shard-$shard.log
            if [ "$coverage_enabled" -eq 1 ]; then
                shard_exec=$coverage/jacoco-shard-$shard.exec
                (
                    java -javaagent:"$jacoco_agent=destfile=$shard_exec,append=false" \
                        -cp "$classpath" dev.mbanucu.phonerouter.TestRunner \
                        $shard_classes >"$log" 2>&1
                ) &
            else
                (
                    java -cp "$classpath" dev.mbanucu.phonerouter.TestRunner \
                        $shard_classes >"$log" 2>&1
                ) &
            fi
            pids="$pids $!"
        fi
        shard=$((shard + 1))
    done
    failed=0
    for pid in $pids; do
        if wait "$pid"; then :; else failed=1; fi
    done
    shard=0
    while [ "$shard" -lt "$parallel_jobs" ]; do
        log=$work/shard-$shard.log
        if [ -f "$log" ]; then
            cat "$log"
        fi
        shard=$((shard + 1))
    done
    if [ "$failed" -ne 0 ]; then
        echo "error: parallel test shard failed" >&2
        exit 1
    fi
fi

if [ "$coverage_enabled" -eq 1 ]; then
    if [ "$parallel_jobs" -gt 1 ]; then
        exec_files=""
        shard=0
        while [ "$shard" -lt "$parallel_jobs" ]; do
            if [ -s "$work/shard-$shard.txt" ]; then
                shard_exec=$coverage/jacoco-shard-$shard.exec
                [ -s "$shard_exec" ] || {
                    echo "error: missing JaCoCo shard exec file: $shard_exec" >&2
                    exit 1
                }
                exec_files="$exec_files $shard_exec"
            fi
            shard=$((shard + 1))
        done
        [ -n "$exec_files" ] || {
            echo "error: no JaCoCo shard exec files produced" >&2
            exit 1
        }
        java -jar "$jacoco_cli" merge $exec_files --destfile "$exec_file" >/dev/null
        rm -f $exec_files
    fi
    [ -s "$exec_file" ] || {
        echo "error: missing JaCoCo exec file: $exec_file" >&2
        exit 1
    }
    java -jar "$jacoco_cli" report "$exec_file" \
        --classfiles "$core_classes" \
        --sourcefiles app/src \
        --html "$coverage/html" \
        --xml "$coverage/jacoco.xml" \
        --csv "$coverage/jacoco.csv" >/dev/null

    python3 scripts/coverage_summary.py "$coverage/jacoco.csv" | tee "$coverage/summary.md"
    python3 scripts/coverage_gate.py "$coverage/jacoco.csv"
fi
echo "OK: $count test class(es) passed"
