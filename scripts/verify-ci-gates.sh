#!/bin/sh
# Self-tests the CI quality gates and fail-closed verifiers with bad and good
# inputs. A gate that accepts a bad input fails this script.
set -eu

here=$(cd "$(dirname "$0")/.." && pwd)
cd "$here"

work=$(mktemp -d "${TMPDIR:-/tmp}/phone-router-ci-gates.XXXXXX")
trap 'rm -rf "$work"' EXIT

failures=0

bad() {
    echo "FAIL: $*" >&2
    failures=$((failures + 1))
}

expect_fail() {
    name=$1
    shift
    if "$@" >"$work/out" 2>&1; then
        bad "$name unexpectedly succeeded"
    elif [ ! -s "$work/out" ]; then
        bad "$name failed without an error message"
    fi
}

expect_fail_contains() {
    name=$1
    needle=$2
    shift 2
    if "$@" >"$work/out" 2>&1; then
        bad "$name unexpectedly succeeded"
    elif ! grep -q -- "$needle" "$work/out"; then
        bad "$name: output missing <$needle>: $(tr '\n' ' ' < "$work/out")"
    fi
}

expect_ok() {
    name=$1
    shift
    if ! "$@" >"$work/out" 2>&1; then
        bad "$name failed: $(tr '\n' ' ' < "$work/out")"
    fi
}

check_coverage_gate() {
    gate=scripts/coverage_gate.py
    : > "$work/empty.csv"
    expect_fail_contains "coverage gate empty CSV" "FAIL" \
        python3 "$gate" "$work/empty.csv"

    printf 'PACKAGE,CLASS,LINE_COVERED,LINE_MISSED,BRANCH_COVERED,BRANCH_MISSED\n' \
        > "$work/header.csv"
    expect_fail_contains "coverage gate header-only CSV" "FAIL" \
        python3 "$gate" "$work/header.csv"

    cat > "$work/negative.csv" <<'CSV'
PACKAGE,CLASS,LINE_COVERED,LINE_MISSED,BRANCH_COVERED,BRANCH_MISSED
p,c,200,-100,80,-10
CSV
    expect_fail_contains "coverage gate negative counts" "negative" \
        python3 "$gate" "$work/negative.csv"

    cat > "$work/zero.csv" <<'CSV'
PACKAGE,CLASS,LINE_COVERED,LINE_MISSED,BRANCH_COVERED,BRANCH_MISSED
p,c,0,0,0,0
CSV
    expect_fail_contains "coverage gate zero totals" "counter" \
        python3 "$gate" "$work/zero.csv"

    cat > "$work/low.csv" <<'CSV'
PACKAGE,CLASS,LINE_COVERED,LINE_MISSED,BRANCH_COVERED,BRANCH_MISSED
p,c,10,90,10,90
CSV
    expect_fail_contains "coverage gate low coverage" "FAIL: line coverage" \
        python3 "$gate" "$work/low.csv"

    cat > "$work/good.csv" <<'CSV'
PACKAGE,CLASS,LINE_COVERED,LINE_MISSED,BRANCH_COVERED,BRANCH_MISSED
p,c,90,10,80,20
CSV
    expect_ok "coverage gate good CSV" python3 "$gate" "$work/good.csv"
}

check_wiki_log_index() {
    repo=$work/wiki-repo
    mkdir -p "$repo/scripts" "$repo/docs/wiki/log"
    cp scripts/wiki_log_index.py "$repo/scripts/"
    printf -- '- 2026-12-18 seed entry\n' > "$repo/docs/wiki/log/2026-12-18-1.md"
    expect_ok "wiki log generate index" \
        python3 "$repo/scripts/wiki_log_index.py"
    expect_ok "wiki log check valid index" \
        python3 "$repo/scripts/wiki_log_index.py" --check

    rm "$repo/docs/wiki/log/_index.md"
    expect_fail_contains "wiki log missing index" "missing" \
        python3 "$repo/scripts/wiki_log_index.py" --check

    expect_ok "wiki log regenerate index" \
        python3 "$repo/scripts/wiki_log_index.py"
    printf -- '- 2026-12-18 changed entry\n' > "$repo/docs/wiki/log/2026-12-18-1.md"
    expect_fail_contains "wiki log stale index" "stale" \
        python3 "$repo/scripts/wiki_log_index.py" --check
    rm "$repo/docs/wiki/log/2026-12-18-1.md"

    printf -- '- 2026-02-30 bad date\n' > "$repo/docs/wiki/log/2026-02-30-2.md"
    if python3 "$repo/scripts/wiki_log_index.py" --check >"$work/out" 2>&1; then
        bad "wiki log invalid calendar date accepted"
    else
        grep -q '2026-02-30' "$work/out" ||
            bad "wiki log invalid date message missing date"
        if grep -q 'Traceback' "$work/out"; then
            bad "wiki log invalid date crashed with traceback"
        fi
    fi
    rm "$repo/docs/wiki/log/2026-02-30-2.md"

    printf -- '- 2026-12-18 bad name\n' > "$repo/docs/wiki/log/bad-name.md"
    if python3 "$repo/docs/wiki_log_index.py" --check >"$work/out" 2>&1; then
        bad "wiki log invalid filename accepted"
    elif grep -q 'Traceback' "$work/out"; then
        bad "wiki log invalid filename crashed with traceback"
    fi
    rm "$repo/docs/wiki/log/bad-name.md"
}

check_coverage_history() {
    history=scripts/coverage_history.py
    cat > "$work/jacoco.csv" <<'CSV'
PACKAGE,CLASS,LINE_COVERED,LINE_MISSED,BRANCH_COVERED,BRANCH_MISSED
p,c,90,10,80,20
CSV
    cat > "$work/history.csv" <<'CSV'
date,commit,line_percent,branch_percent
2026-12-18,abc1234,80.00,70.00
CSV
    cp "$work/history.csv" "$work/history.before"

    : > "$work/empty.csv"
    expect_fail_contains "coverage history invalid jacoco" "FAIL" \
        python3 "$history" append "$work/history.csv" "$work/empty.csv" 2026-12-19 def5678
    cmp -s "$work/history.csv" "$work/history.before" ||
        bad "coverage history was truncated or changed before jacoco validation"
    cp "$work/history.before" "$work/history.csv"

    expect_fail_contains "coverage history invalid date" "date" \
        python3 "$history" append "$work/history.csv" "$work/jacoco.csv" 2026-02-30 def5678
    cmp -s "$work/history.csv" "$work/history.before" ||
        bad "coverage history changed on invalid date"

    printf 'date,commit,line_percent,branch_percent\n2026-12-18,abc,not-a-number,70\n' \
        > "$work/bad-history.csv"
    cp "$work/bad-history.csv" "$work/bad-history.before"
    expect_fail_contains "coverage history validates existing rows" "percent" \
        python3 "$history" append "$work/bad-history.csv" "$work/jacoco.csv" 2026-12-19 def5678
    cmp -s "$work/bad-history.csv" "$work/bad-history.before" ||
        bad "coverage history changed an invalid existing file"

    python3 "$history" append "$work/history.csv" "$work/jacoco.csv" 2026-12-19 def5678 >/dev/null
    python3 "$history" append "$work/history.csv" "$work/jacoco.csv" 2026-12-19 def5678 >/dev/null
    rows=$(($(wc -l < "$work/history.csv") - 1))
    if [ "$rows" -ne 2 ]; then
        bad "coverage history did not dedupe repeated commit: got $rows rows"
        cat "$work/history.csv" >&2
    fi
    if find "$work" -maxdepth 1 -name '*.tmp' | grep -q .; then
        bad "coverage history left temp files behind"
    fi

    python3 "$history" append "$work/history.csv" "$work/jacoco.csv" 2026-12-20 def5678 >/dev/null
    rows=$(($(wc -l < "$work/history.csv") - 1))
    if [ "$rows" -ne 2 ]; then
        bad "coverage history duplicate append grew to $rows rows"
    fi
    grep -q '^2026-12-20,def5678,90.00,80.00$' "$work/history.csv" ||
        bad "coverage history did not update the existing commit row"
}

check_architecture_gate() {
    gate=scripts/architecture_check.py
    mkdir -p "$work/core-bad" "$work/core-good"
    printf 'class A { String v = android.os.Build.VERSION.RELEASE; }\n' \
        > "$work/core-bad/A.java"
    expect_fail_contains "architecture fully-qualified android" "android" \
        python3 "$gate" "$work/core-bad"
    printf 'import android.app.Activity;\nclass B {}\n' > "$work/core-bad/B.java"
    rm "$work/core-bad/A.java"
    expect_fail_contains "architecture android import" "android" \
        python3 "$gate" "$work/core-bad"
    printf 'class Good {}\n' > "$work/core-good/Good.java"
    expect_ok "architecture clean core" python3 "$gate" "$work/core-good"
    expect_fail_contains "architecture missing core" "FAIL" \
        python3 "$gate" "$work/core-missing"
}

check_format_script() {
    repo=$work/format-repo
    fakebin=$work/format-bin
    mkdir -p "$repo/app/src" "$repo/test" "$fakebin"
    cp format.sh "$repo/format.sh"
    printf 'ORIGINAL\n' > "$repo/app/src/A.java"
    printf 'ORIGINAL\n' > "$repo/test/ATest.java"
    cat > "$fakebin/curl" <<'EOF'
#!/bin/sh
while [ "$#" -gt 0 ]; do
    if [ "$1" = "-o" ]; then
        shift
        printf 'jar' > "$1"
        exit 0
    fi
    shift
done
exit 0
EOF
    cat > "$fakebin/sha256sum" <<'EOF'
#!/bin/sh
cat >/dev/null || true
exit 0
EOF
    cat > "$fakebin/java" <<'EOF'
#!/bin/sh
mode=
last=
for arg in "$@"; do
    case "$arg" in
        --replace) mode=replace ;;
        --dry-run) mode=check ;;
    esac
    last=$arg
done
if [ "$mode" = replace ]; then
    printf 'REWRITTEN\n' > "$last"
fi
exit 0
EOF
    chmod +x "$fakebin/curl" "$fakebin/sha256sum" "$fakebin/java"

    set +e
    XDG_CACHE_HOME="$work/format-cache" PATH="$fakebin:$PATH" \
        "$repo/format.sh" --bogus >"$work/out" 2>&1
    status=$?
    set -e
    if [ "$status" -ne 2 ]; then
        bad "format.sh unknown arg exit $status (want 2)"
    fi
    grep -q 'ORIGINAL' "$repo/app/src/A.java" &&
        grep -q 'ORIGINAL' "$repo/test/ATest.java" ||
        bad "format.sh unknown arg rewrote sources"
    grep -q 'usage:' "$work/out" || bad "format.sh unknown arg did not print usage"

    grep -q -- '--retry' format.sh || bad "format.sh jar download lacks curl retry"
    grep -q -- '--retry' test.sh || bad "test.sh jar download lacks curl retry"
}

check_release_variant() {
    repo=$work/release-repo
    fakebin=$work/release-bin
    mkdir -p "$repo/scripts" "$repo/out" "$fakebin"
    cp scripts/verify-release-variant.sh "$repo/scripts/"
    cat > "$repo/build.sh" <<'EOF'
#!/bin/sh
case "${1:-release}" in
    release) printf 'broken release apk\n' > out/phone-router.apk ;;
    debug) printf 'debug apk\n' > out/phone-router-debug.apk ;;
esac
EOF
    chmod +x "$repo/build.sh"
    cat > "$fakebin/aapt" <<'EOF'
#!/bin/sh
action=$1
subcommand=$2
apk=$3
case "$apk" in
    *phone-router-debug.apk)
        if [ "$action" = dump ] && [ "$subcommand" = xmltree ]; then
            printf 'android:debuggable(0x0101000f)=(type 0x12)0xffffffff\n'
            exit 0
        fi
        if [ "$action" = dump ] && [ "$subcommand" = badging ]; then
            printf "package: name='dev.mbanucu.phonerouter'\n"
            exit 0
        fi
        ;;
    *)
        if [ "${FAKE_AAPT_BROKEN_RELEASE:-0}" = 1 ]; then
            echo "ERROR: not a zip archive" >&2
            exit 1
        fi
        if [ "$action" = dump ] && [ "$subcommand" = xmltree ]; then
            printf 'application\n'
            exit 0
        fi
        if [ "$action" = dump ] && [ "$subcommand" = badging ]; then
            printf "package: name='dev.mbanucu.phonerouter'\n"
            exit 0
        fi
        ;;
esac
exit 1
EOF
    chmod +x "$fakebin/aapt"

    expect_fail_contains "release variant broken APK" "broken APK" \
        env PATH="$fakebin:$PATH" FAKE_AAPT_BROKEN_RELEASE=1 \
        "$repo/scripts/verify-release-variant.sh"

    expect_ok "release variant good APKs" \
        env PATH="$fakebin:$PATH" "$repo/scripts/verify-release-variant.sh"
}

check_missing_binary_skips() {
    minbin=$work/minbin
    mkdir -p "$minbin"
    ln -s "$(command -v dirname)" "$minbin/dirname"
    for script in \
        scripts/verify-cloudflared.sh \
        scripts/verify-ssh-runners.sh \
        scripts/verify-supervisor.sh \
        scripts/verify-tailscale-serve.sh \
        scripts/verify-zrok.sh; do
        set +e
        env -i PATH="$minbin" HOME="$work" /bin/sh "$script" >"$work/out" 2>&1
        status=$?
        set -e
        if [ "$status" -ne 77 ]; then
            bad "$script missing binary exited $status (want skip 77): $(tr '\n' ' ' < "$work/out")"
        fi
    done
}

check_test_presence() {
    repo=$work/test-presence
    mkdir -p "$repo/app/src/p" "$repo/test/p" "$repo/test/q"
    git init -q -b main "$repo"
    git -C "$repo" config user.email test@example.com
    git -C "$repo" config user.name Test
    printf 'class A {\n}\n' > "$repo/app/src/p/A.java"
    printf 'class ATest {\n  static void existing() {}\n}\n' > "$repo/test/p/ATest.java"
    git -C "$repo" add .
    git -C "$repo" commit -qm base
    base=$(git -C "$repo" rev-parse HEAD)

    prepare_case() {
        git -C "$repo" checkout -q -B "$1" "$base"
    }
    finish_case() {
        git -C "$repo" add -A
        git -C "$repo" commit -qm "$1"
        git -C "$repo" rev-parse HEAD
    }

    prepare_case source-only
    printf '// source change\n' >> "$repo/app/src/p/A.java"
    head=$(finish_case source-only)
    expect_fail_contains "test presence source only" "paired test" \
        python3 scripts/test_presence.py --repo "$repo" "$base" "$head"

    prepare_case unrelated-test
    printf '// source change\n' >> "$repo/app/src/p/A.java"
    printf 'class BTest {}\n' > "$repo/test/q/BTest.java"
    head=$(finish_case unrelated-test)
    expect_fail_contains "test presence unrelated package test" "paired test" \
        python3 scripts/test_presence.py --repo "$repo" "$base" "$head"

    prepare_case verify-only
    printf '// source change\n' >> "$repo/app/src/p/A.java"
    printf 'class AVerify {}\n' > "$repo/test/p/AVerify.java"
    head=$(finish_case verify-only)
    expect_fail_contains "test presence Verify fixture only" "paired test" \
        python3 scripts/test_presence.py --repo "$repo" "$base" "$head"

    prepare_case deletion-only
    printf '// source change\n' >> "$repo/app/src/p/A.java"
    printf 'class ATest {\n}\n' > "$repo/test/p/ATest.java"
    head=$(finish_case deletion-only)
    expect_fail_contains "test presence deletion-only test" "paired test" \
        python3 scripts/test_presence.py --repo "$repo" "$base" "$head"

    prepare_case paired-test
    printf '// source change\n' >> "$repo/app/src/p/A.java"
    printf '  static void added() {}\n' >> "$repo/test/p/ATest.java"
    head=$(finish_case paired-test)
    expect_ok "test presence paired package test" \
        python3 scripts/test_presence.py --repo "$repo" "$base" "$head"
}

check_ci_wiring() {
    expect_ok "ci wiring check" python3 scripts/ci_wiring_check.py

    repo=$work/wiring-repo
    mkdir -p "$repo/.github" "$repo/scripts"
    cp -R .github/workflows "$repo/.github/workflows"
    cp -R test "$repo/test"
    cp scripts/verify-*.sh "$repo/scripts/"
    expect_ok "ci wiring check temp root" python3 scripts/ci_wiring_check.py "$repo"

    sed 's|actions/checkout@[0-9a-f]\{40\}|actions/checkout@v7|' \
        "$repo/.github/workflows/build.yml" > "$repo/.github/workflows/build.yml.tmp"
    mv "$repo/.github/workflows/build.yml.tmp" "$repo/.github/workflows/build.yml"
    expect_fail_contains "ci wiring tag-pinned action" "SHA" \
        python3 scripts/ci_wiring_check.py "$repo"

    printf 'final class UnwiredVerify {}\n' > "$repo/test/dev/mbanucu/phonerouter/core/UnwiredVerify.java"
    cp .github/workflows/build.yml "$repo/.github/workflows/build.yml"
    expect_fail_contains "ci wiring unclassified Verify class" "UnwiredVerify" \
        python3 scripts/ci_wiring_check.py "$repo"
}

check_coverage_gate
check_wiki_log_index
check_coverage_history
check_architecture_gate
check_format_script
check_release_variant
check_missing_binary_skips
check_test_presence
check_ci_wiring

if [ "$failures" -ne 0 ]; then
    echo "FAIL verify-ci-gates: $failures check(s) failed" >&2
    exit 1
fi
echo "PASS verify-ci-gates"
