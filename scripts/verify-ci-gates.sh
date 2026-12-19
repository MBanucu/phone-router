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

check_wiki_lint() {
    lint=scripts/wiki_lint.py
    good=$work/wiki-lint-good
    case_dir=$work/wiki-lint-case
    mkdir -p "$good/docs/wiki/log" "$good/docs/decisions" \
        "$good/app" "$good/agent" "$good/scripts" "$good/test" \
        "$good/config" "$good/_tools"
    printf '# Root contract\n' > "$good/CONTEXT.md"
    printf '# Docs contract\n' > "$good/docs/CONTEXT.md"
    printf '# App contract\n' > "$good/app/CONTEXT.md"
    printf '# Agent contract\n' > "$good/agent/CONTEXT.md"
    printf '# Scripts contract\n' > "$good/scripts/CONTEXT.md"
    printf '# Test contract\n' > "$good/test/CONTEXT.md"
    printf '# Config contract\n' > "$good/config/CONTEXT.md"
    printf '# Tools contract\n' > "$good/_tools/CONTEXT.md"
    cat > "$good/docs/wiki/index.md" <<'EOF'
# Wiki

- [state](state.md)
- [topic](topic.md)
- [log](log.md)
- [context](CONTEXT.md)
EOF
    cat > "$good/docs/wiki/state.md" <<'EOF'
# State checkpoint

Updated: 2026-12-18.

## Done
- Epic 1 done.

## In flight
- Nothing.

## Next
- Epic 2.

## Blockers / open
- None.
EOF
    cat > "$good/docs/wiki/topic.md" <<'EOF'
# Topic

See decision 0001 and [state](state.md).
EOF
    printf '# Wiki log\n' > "$good/docs/wiki/log.md"
    printf '# Wiki contract\n' > "$good/docs/wiki/CONTEXT.md"
    printf '# Log contract\n' > "$good/docs/wiki/log/CONTEXT.md"
    printf -- '- 2026-12-18 seed entry\n' > "$good/docs/wiki/log/2026-12-18-1.md"
    printf '# Decisions shelf\n' > "$good/docs/decisions/CONTEXT.md"
    cat > "$good/docs/decisions/0001-test.md" <<'EOF'
---
title: Test decision
description: "A test decision."
status: accepted
date: 2026-12-18
tags: [test]
type: decision
---

# Test decision
EOF
    printf -- '- [Test decision](0001-test.md) - A test decision. (accepted)\n' \
        > "$good/docs/decisions/_index.md"

    reset_case() {
        rm -rf "$case_dir"
        cp -R "$good" "$case_dir"
    }

    reset_case
    expect_ok "wiki lint good fixture" python3 "$lint" "$case_dir"

    reset_case
    rm "$case_dir/CONTEXT.md"
    expect_fail_contains "wiki lint missing root contract" "missing CONTEXT.md" \
        python3 "$lint" "$case_dir"

    reset_case
    rm "$case_dir/docs/wiki/CONTEXT.md"
    expect_fail_contains "wiki lint missing wiki contract" "missing docs/wiki/CONTEXT.md" \
        python3 "$lint" "$case_dir"

    reset_case
    rm "$case_dir/scripts/CONTEXT.md"
    expect_fail_contains "wiki lint missing scripts contract" "missing scripts/CONTEXT.md" \
        python3 "$lint" "$case_dir"

    reset_case
    : > "$case_dir/app/CONTEXT.md"
    expect_fail_contains "wiki lint empty app contract" "empty app/CONTEXT.md" \
        python3 "$lint" "$case_dir"

    reset_case
    printf '# Config contract\n' > "$case_dir/config/CONTEXT.md"
    i=0
    while [ "$i" -lt 61 ]; do
        printf '# pad\n' >> "$case_dir/config/CONTEXT.md"
        i=$((i + 1))
    done
    expect_fail_contains "wiki lint oversized config contract" "contract exceeds 60 lines" \
        python3 "$lint" "$case_dir"

    reset_case
    printf '# App contract\n\n[missing](../missing.md)\n' > "$case_dir/app/CONTEXT.md"
    expect_fail_contains "wiki lint broken contract link" "broken link ../missing.md" \
        python3 "$lint" "$case_dir"

    reset_case
    printf 'not a heading\n' > "$case_dir/test/CONTEXT.md"
    expect_fail_contains "wiki lint contract missing H1" "missing H1 heading" \
        python3 "$lint" "$case_dir"

    reset_case
    rm -rf "$case_dir/docs/wiki"
    expect_fail_contains "wiki lint missing wiki" "missing docs/wiki" \
        python3 "$lint" "$case_dir"

    reset_case
    : > "$case_dir/docs/wiki/index.md"
    expect_fail_contains "wiki lint empty index" "empty docs/wiki/index.md" \
        python3 "$lint" "$case_dir"

    reset_case
    printf '# Orphan\n\nNot linked.\n' > "$case_dir/docs/wiki/orphan.md"
    expect_fail_contains "wiki lint orphan page" "not linked from index.md" \
        python3 "$lint" "$case_dir"

    reset_case
    printf '\n[missing](missing.md)\n' >> "$case_dir/docs/wiki/topic.md"
    expect_fail_contains "wiki lint broken link" "broken link missing.md" \
        python3 "$lint" "$case_dir"

    reset_case
    printf '# Bad topic\n' > "$case_dir/docs/wiki/broken-link.md"
    printf '[bad](missing.md)\n' >> "$case_dir/docs/wiki/broken-link.md"
    sed -i '/\[log\]/a - [broken](broken-link.md)' "$case_dir/docs/wiki/index.md"
    expect_fail_contains "wiki lint nested page broken link" "broken link missing.md" \
        python3 "$lint" "$case_dir"

    reset_case
    sed -i '/## Next/,$d' "$case_dir/docs/wiki/state.md"
    expect_fail_contains "wiki lint state missing section" "missing section ## Next" \
        python3 "$lint" "$case_dir"

    reset_case
    sed -i '/## In flight/i - Old work in review.' "$case_dir/docs/wiki/state.md"
    expect_fail_contains "wiki lint state stale done claim" "Done section" \
        python3 "$lint" "$case_dir"

    reset_case
    sed -i 's/2026-12-18\./2026-02-30./' "$case_dir/docs/wiki/state.md"
    expect_fail_contains "wiki lint state invalid date" "invalid calendar date" \
        python3 "$lint" "$case_dir"

    reset_case
    rm "$case_dir/docs/wiki/log/2026-12-18-1.md"
    expect_fail_contains "wiki lint empty log shelf" "no entries" \
        python3 "$lint" "$case_dir"

    reset_case
    sed -i 's/decision 0001/decision 0099/' "$case_dir/docs/wiki/topic.md"
    expect_fail_contains "wiki lint missing decision ref" "missing decision record 0099" \
        python3 "$lint" "$case_dir"

    reset_case
    rm -rf "$case_dir/docs/decisions"
    expect_fail_contains "wiki lint missing decisions shelf" "missing docs/decisions" \
        python3 "$lint" "$case_dir"

    reset_case
    cp "$case_dir/docs/decisions/0001-test.md" "$case_dir/docs/decisions/0002-orphan.md"
    expect_fail_contains "wiki lint unindexed decision" "not linked from docs/decisions/_index.md" \
        python3 "$lint" "$case_dir"

    reset_case
    cp "$case_dir/docs/decisions/0001-test.md" "$case_dir/docs/decisions/0001-duplicate.md"
    printf -- '- [Duplicate](0001-duplicate.md) - A duplicate number. (accepted)\n' \
        >> "$case_dir/docs/decisions/_index.md"
    expect_fail_contains "wiki lint duplicate decision number" "duplicate decision number 0001" \
        python3 "$lint" "$case_dir"

    reset_case
    sed -i 's/status: accepted/status: maybe/' "$case_dir/docs/decisions/0001-test.md"
    expect_fail_contains "wiki lint invalid decision status" "status must be" \
        python3 "$lint" "$case_dir"

    reset_case
    sed -i 's/date: 2026-12-18/date: 2026-02-30/' "$case_dir/docs/decisions/0001-test.md"
    expect_fail_contains "wiki lint invalid decision date" "invalid calendar date" \
        python3 "$lint" "$case_dir"

    reset_case
    printf '# No frontmatter\n' > "$case_dir/docs/decisions/0002-bad.md"
    printf -- '- [Bad](0002-bad.md)\n' >> "$case_dir/docs/decisions/_index.md"
    expect_fail_contains "wiki lint missing decision frontmatter" "missing YAML frontmatter" \
        python3 "$lint" "$case_dir"

    reset_case
    printf -- '- [Gone](0099-gone.md)\n' >> "$case_dir/docs/decisions/_index.md"
    expect_fail_contains "wiki lint stale decision index link" "broken link 0099-gone.md" \
        python3 "$lint" "$case_dir"

    reset_case
    printf '\377\376' > "$case_dir/docs/wiki/topic.md"
    if python3 "$lint" "$case_dir" >"$work/out" 2>&1; then
        bad "wiki lint invalid UTF-8 unexpectedly succeeded"
    elif grep -q 'Traceback' "$work/out"; then
        bad "wiki lint invalid UTF-8 crashed with traceback"
    fi
}

check_use_case_svgs() {
    repo=$work/use-case-repo
    good_svg=$work/use-case-good.svg
    mkdir -p "$repo/docs/use-cases/00-demo"
    cat > "$good_svg" <<'SVG'
<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 400 200" role="img">
  <title>Demo step</title>
  <defs>
    <marker id="arrow" viewBox="0 0 10 10" refX="10" refY="5" markerWidth="7" markerHeight="7" orient="auto">
      <path d="M0,0 L10,5 L0,10 z" fill="#7c3aed"/>
    </marker>
  </defs>
  <rect x="20" y="20" width="100" height="40" fill="#ffffff" stroke="#c9d4de"/>
  <rect x="220" y="20" width="100" height="40" fill="#ffffff" stroke="#c9d4de"/>
  <text x="30" y="45">A</text>
  <text x="230" y="45">B</text>
  <path d="M120,40 L220,40" fill="none" stroke="#7c3aed" marker-end="url(#arrow)"/>
</svg>
SVG
    cp "$good_svg" "$repo/docs/use-cases/00-demo/step-01-demo.svg"
    cat > "$repo/docs/use-cases/00-demo/README.md" <<'MD'
# Demo use case

![Step 1](step-01-demo.svg)
MD
    cat > "$repo/docs/use-cases/README.md" <<'MD'
# Use cases

- [Demo](00-demo/README.md)
MD
    expect_ok "use case svg validator good fixture" \
        python3 scripts/use_case_svgs.py "$repo"

    expect_fail_contains "use case svg malformed XML" "invalid XML" \
        sh -c "printf '<svg xmlns=\"http://www.w3.org/2000/svg\"><title>x</title>' > '$repo/docs/use-cases/00-demo/step-01-demo.svg' && python3 scripts/use_case_svgs.py '$repo'"
    cp "$good_svg" "$repo/docs/use-cases/00-demo/step-01-demo.svg"

    sed 's/marker-end=/marker-start=/' "$good_svg" \
        > "$repo/docs/use-cases/00-demo/step-01-demo.svg"
    expect_fail_contains "use case svg multiheaded arrow" "single-headed" \
        python3 scripts/use_case_svgs.py "$repo"

    sed 's/L220,40/L215,40/' "$good_svg" \
        > "$repo/docs/use-cases/00-demo/step-01-demo.svg"
    expect_fail_contains "use case svg arrow off boundary" "not on a rectangle boundary" \
        python3 scripts/use_case_svgs.py "$repo"

    sed '/<title>/d' "$good_svg" \
        > "$repo/docs/use-cases/00-demo/step-01-demo.svg"
    expect_fail_contains "use case svg missing title" "missing non-empty <title>" \
        python3 scripts/use_case_svgs.py "$repo"

    sed 's/<text x="230" y="45">B<\/text>/<text x="30" y="45">B<\/text>/' "$good_svg" \
        > "$repo/docs/use-cases/00-demo/step-01-demo.svg"
    expect_fail_contains "use case svg overlapping labels" "text overlap" \
        python3 scripts/use_case_svgs.py "$repo"
    cp "$good_svg" "$repo/docs/use-cases/00-demo/step-01-demo.svg"

    cp "$good_svg" "$repo/docs/use-cases/00-demo/step-02-demo.svg"
    expect_fail_contains "use case svg step embed order" "embedded in order" \
        python3 scripts/use_case_svgs.py "$repo"
    rm "$repo/docs/use-cases/00-demo/step-02-demo.svg"

    rm "$repo/docs/use-cases/00-demo/README.md"
    expect_fail_contains "use case svg missing folder README" "missing README.md" \
        python3 scripts/use_case_svgs.py "$repo"
    rm -rf "$repo/docs/use-cases"
    expect_fail_contains "use case svg missing shelf" "missing docs/use-cases" \
        python3 scripts/use_case_svgs.py "$repo"

    expect_ok "use case svg actual docs" python3 scripts/use_case_svgs.py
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

    expect_fail_contains "coverage summary blank current commit" "non-blank" \
        python3 scripts/coverage_summary.py "$work/jacoco.csv" \
        --history "$work/history.csv" --current-commit ""
    expect_fail_contains "coverage summary unknown option" "usage" \
        python3 scripts/coverage_summary.py "$work/jacoco.csv" --bogus x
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

check_install_script() {
    repo=$work/install-repo
    fakebin=$work/install-bin
    state=$work/install-state
    fixture=$work/install-installed.apk
    mkdir -p "$repo" "$fakebin"
    cp install.sh "$repo/install.sh"
    printf 'APK-RELEASE\n' > "$fixture"
    cat > "$repo/build.sh" <<'EOF'
#!/bin/sh
variant=${1:-release}
mkdir -p out
case "$variant" in
    release) printf 'APK-RELEASE\n' > out/phone-router.apk ;;
    debug) printf 'APK-DEBUG\n' > out/phone-router-debug.apk ;;
    *) exit 2 ;;
esac
printf '%s\n' "$variant" > out/build-variant
EOF
    chmod +x "$repo/build.sh"
    cat > "$fakebin/aapt" <<'EOF'
#!/bin/sh
printf "package: name='dev.mbanucu.phonerouter' versionCode='%s' versionName='1.0'\n" "${FAKE_APK_VERSION:-1}"
EOF
    cat > "$fakebin/apksigner" <<'EOF'
#!/bin/sh
file=
for arg in "$@"; do
    file=$arg
done
if grep -q 'KEY-B' "$file" 2>/dev/null; then
    digest=bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb
else
    digest=aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa
fi
printf 'V3.0 Signer: certificate SHA-256 digest: %s\n' "$digest"
EOF
    cat > "$fakebin/adb" <<'EOF'
#!/bin/sh
state=${FAKE_ADB_STATE:?}
if [ "${1:-}" = "-s" ]; then
    shift 2
fi
printf '%s\n' "$*" >> "$state/log"
cmd=${1:-}
shift || true
case "$cmd" in
    get-state)
        cat "$state/state" 2>/dev/null || printf 'device\n'
        ;;
    shell)
        sub=${1:-}
        shift || true
        case "$sub" in
            pm)
                if [ "${1:-}" = path ] && [ -f "$state/installed" ]; then
                    printf 'package:/data/app/base.apk\n'
                fi
                ;;
            dumpsys)
                if [ -f "$state/installed" ]; then
                    flags='HAS_CODE ALLOW_CLEAR_USER_DATA ALLOW_BACKUP'
                    if [ "$(cat "$state/debuggable" 2>/dev/null || printf '0')" = 1 ]; then
                        flags="$flags DEBUGGABLE"
                    fi
                    printf 'Packages:\n  Package [dev.mbanucu.phonerouter] (abc):\n'
                    printf '    versionCode=%s minSdk=26 targetSdk=35\n' \
                        "$(cat "$state/version" 2>/dev/null || printf '1')"
                    printf '    pkgFlags=[ %s ]\n' "$flags"
                    printf '      firstInstallTime=%s\n' \
                        "$(cat "$state/first_install" 2>/dev/null || printf '2026-12-18 00:00:00')"
                fi
                ;;
            am)
                ;;
            pidof)
                printf '4242\n'
                ;;
            run-as)
                pkg=${1:-}
                if [ "$pkg" = dev.mbanucu.phonerouter ] &&
                    [ "$(cat "$state/debuggable" 2>/dev/null || printf '0')" = 1 ]; then
                    exit 0
                fi
                printf 'run-as: package not debuggable: %s\n' "$pkg" >&2
                exit 1
                ;;
        esac
        ;;
    pull)
        cp "$state/installed_apk" "${2:?}"
        ;;
    exec-out)
        if [ "${1:-}" = run-as ] &&
            [ "${2:-}" = dev.mbanucu.phonerouter ] &&
            [ "$(cat "$state/debuggable" 2>/dev/null || printf '0')" = 1 ]; then
            tmp=$(mktemp -d "${TMPDIR:-/tmp}/fake-runas.XXXXXX")
            mkdir -p "$tmp/databases"
            printf 'db\n' > "$tmp/databases/registry.db"
            tar -cf - -C "$tmp" databases
            rm -rf "$tmp"
            exit 0
        fi
        printf 'run-as: package not debuggable\n' >&2
        exit 1
        ;;
    backup)
        file=
        while [ "$#" -gt 0 ]; do
            if [ "$1" = "-f" ]; then
                file=${2:?}
                shift 2
                continue
            fi
            shift
        done
        mode=$(cat "$state/backup_mode" 2>/dev/null || printf 'success')
        case "$mode" in
            success)
                printf 'ANDROID BACKUP\n5\n1\nnone\npayload\n' > "$file"
                exit 0
                ;;
            empty)
                : > "$file"
                exit 0
                ;;
            fail)
                : > "$file"
                printf 'adb: backup failed\n' >&2
                exit 1
                ;;
        esac
        ;;
    install)
        printf 'Success\n'
        if [ "$(cat "$state/install_wipe" 2>/dev/null || printf '0')" = 1 ]; then
            printf '2026-12-19 00:00:00\n' > "$state/first_install"
        fi
        : > "$state/installed"
        ;;
    uninstall|clear)
        exit 0
        ;;
esac
EOF
    chmod +x "$fakebin/aapt" "$fakebin/apksigner" "$fakebin/adb"

    reset_install_state() {
        rm -rf "$state" "$repo/out/backups"
        mkdir -p "$state"
        : > "$state/log"
        printf '1\n' > "$state/version"
        printf '2026-12-18 00:00:00\n' > "$state/first_install"
        printf 'success\n' > "$state/backup_mode"
        printf '0\n' > "$state/install_wipe"
        printf '0\n' > "$state/debuggable"
        printf 'device\n' > "$state/state"
        cp "$fixture" "$state/installed_apk"
    }

    run_install() {
        env PATH="$fakebin:$PATH" FAKE_ADB_STATE="$state" \
            FAKE_APK_VERSION="${FAKE_APK_VERSION:-1}" \
            ANDROID_SERIAL=fake-device "$repo/install.sh" "$@"
    }

    assert_no_destructive_adb() {
        if grep -Eq 'uninstall|clear' "$state/log"; then
            bad "$1: install.sh used a destructive adb command: $(tr '\n' ' ' < "$state/log")"
        fi
    }

    assert_backup_before_install() {
        marker=$1
        backup_line=$(grep -n "^$marker" "$state/log" | head -n1 | cut -d: -f1)
        install_line=$(grep -n '^install ' "$state/log" | head -n1 | cut -d: -f1)
        if [ -z "$backup_line" ] || [ -z "$install_line" ] ||
            [ "$backup_line" -ge "$install_line" ]; then
            bad "$2: backup did not run before install: $(tr '\n' ' ' < "$state/log")"
        fi
    }

    reset_install_state
    rm -f "$state/installed"
    expect_ok "install fresh preserves data" run_install debug
    grep -q '^install -r --no-incremental out/phone-router-debug.apk$' \
        "$state/log" || bad "install fresh did not use non-incremental -r install"
    grep -q '^shell am start ' "$state/log" ||
        bad "install fresh did not launch MainActivity"
    grep -q '^shell pidof dev.mbanucu.phonerouter$' "$state/log" ||
        bad "install fresh did not check the process"
    [ "$(cat "$repo/out/build-variant")" = debug ] ||
        bad "install fresh built the wrong variant"
    assert_no_destructive_adb "install fresh"

    reset_install_state
    : > "$state/installed"
    printf '1\n' > "$state/debuggable"
    expect_ok "install debug backs up app data" run_install debug
    grep -q '^exec-out run-as dev.mbanucu.phonerouter tar ' "$state/log" ||
        bad "debug install did not create a run-as tar backup"
    assert_backup_before_install 'exec-out run-as ' "install debug"
    backup=$(find "$repo/out/backups" -type f 2>/dev/null | head -n1)
    case "$backup" in
        *.tar) ;;
        *) bad "debug install backup is not a .tar: $backup" ;;
    esac
    [ -s "$backup" ] && tar -tf "$backup" >/dev/null 2>&1 ||
        bad "debug install backup is missing or not a tar"
    assert_no_destructive_adb "install debug"

    reset_install_state
    : > "$state/installed"
    expect_ok "install release falls back to adb backup" run_install release
    grep -q '^backup -f ' "$state/log" ||
        bad "release install did not use adb backup"
    assert_backup_before_install 'backup ' "install release"
    backup=$(find "$repo/out/backups" -type f 2>/dev/null | head -n1)
    case "$backup" in
        *.ab) ;;
        *) bad "release install backup is not a .ab: $backup" ;;
    esac
    [ "$(sed -n '1p' "$backup" 2>/dev/null)" = "ANDROID BACKUP" ] ||
        bad "release install backup has no Android backup header"
    assert_no_destructive_adb "install release"

    reset_install_state
    : > "$state/installed"
    printf '1\n' > "$state/debuggable"
    expect_ok "install variant switch warns" run_install release
    grep -qi 'warning.*release' "$work/out" &&
        grep -qi 'debug' "$work/out" ||
        bad "variant switch did not warn about debug/release"
    assert_no_destructive_adb "install variant switch"

    reset_install_state
    : > "$state/installed"
    printf 'KEY-B\n' > "$state/installed_apk"
    expect_fail_contains "install signing mismatch fails" "different signing key" \
        run_install release
    if grep -q '^install ' "$state/log"; then
        bad "install signing mismatch still ran adb install"
    fi
    assert_no_destructive_adb "install signing mismatch"

    reset_install_state
    : > "$state/installed"
    printf '2\n' > "$state/version"
    FAKE_APK_VERSION=1 expect_fail_contains "install downgrade fails" "downgrade" \
        run_install release
    if grep -q '^install ' "$state/log"; then
        bad "install downgrade still ran adb install"
    fi
    assert_no_destructive_adb "install downgrade"

    reset_install_state
    : > "$state/installed"
    printf 'fail\n' > "$state/backup_mode"
    expect_fail_contains "install failed backup fails" "backup" run_install release
    if grep -q '^install ' "$state/log"; then
        bad "install failed backup still ran adb install"
    fi
    assert_no_destructive_adb "install failed backup"

    reset_install_state
    : > "$state/installed"
    printf 'empty\n' > "$state/backup_mode"
    expect_fail_contains "install empty backup fails" "backup" run_install release
    if grep -q '^install ' "$state/log"; then
        bad "install empty backup still ran adb install"
    fi
    assert_no_destructive_adb "install empty backup"

    reset_install_state
    : > "$state/installed"
    printf '1\n' > "$state/install_wipe"
    expect_fail_contains "install detects wiped data" "data may have been wiped" \
        run_install release
    grep -q '^install ' "$state/log" ||
        bad "install data-loss detection did not run install"
    assert_no_destructive_adb "install data-loss detection"

    if ! grep -q 'KEYSTORE:-$HOME/.android/debug.keystore\|KEYSTORE=\$HOME/.android/debug.keystore' \
        build.sh; then
        bad "build.sh does not pin one persistent signing keystore for both variants"
    fi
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

check_verify_java_env() {
    helper=scripts/verify-java.sh
    if [ ! -f "$helper" ]; then
        bad "missing shared verify Java helper: $helper"
        return
    fi

    prebuilt=$work/verify-java-classes
    mkdir -p "$prebuilt/dev/mbanucu/phonerouter/core"
    : > "$prebuilt/dev/mbanucu/phonerouter/core/RouterHandler.class"
    expect_ok "verify java accepts prebuilt core classes" \
        env PHONE_ROUTER_CORE_CLASSES="$prebuilt" \
        sh -c '. ./scripts/verify-java.sh; load_core_classes "$1"; [ "$core_classes" = "$PHONE_ROUTER_CORE_CLASSES" ]' \
        sh "$work"

    expect_fail_contains "verify java rejects missing prebuilt classes" \
        "PHONE_ROUTER_CORE_CLASSES" \
        env PHONE_ROUTER_CORE_CLASSES="$work/missing-verify-classes" \
        sh -c '. ./scripts/verify-java.sh; load_core_classes "$1"' sh "$work"

    mkdir -p "$work/empty-verify-classes"
    expect_fail_contains "verify java rejects empty prebuilt classes" \
        "RouterHandler.class" \
        env PHONE_ROUTER_CORE_CLASSES="$work/empty-verify-classes" \
        sh -c '. ./scripts/verify-java.sh; load_core_classes "$1"' sh "$work"

    expect_fail_contains "verify compile helper requires output dir" "usage" \
        ./scripts/verify-compile-core.sh
}

check_fast_tests() {
    for required in \
        scripts/test_selector.py \
        scripts/test_compile.py \
        scripts/test_isolation_audit.py \
        test/dev/mbanucu/phonerouter/TestRunner.java; do
        if [ ! -f "$required" ]; then
            bad "fast tests missing $required"
            return
        fi
    done

    repo=$work/fast-tests-repo
    mkdir -p "$repo/scripts" "$repo/test/dev/mbanucu/phonerouter/core" \
        "$repo/app/src/dev/mbanucu/phonerouter/core"
    cp test.sh "$repo/test.sh"
    cp scripts/test_selector.py scripts/test_compile.py \
        scripts/test_isolation_audit.py "$repo/scripts/"
    cp test/dev/mbanucu/phonerouter/TestRunner.java \
        "$repo/test/dev/mbanucu/phonerouter/TestRunner.java"
    cat > "$repo/app/src/dev/mbanucu/phonerouter/core/Alpha.java" <<'JAVA'
package dev.mbanucu.phonerouter.core;

public final class Alpha {
  public static int value() {
    return 1;
  }
}
JAVA
    cat > "$repo/app/src/dev/mbanucu/phonerouter/core/Beta.java" <<'JAVA'
package dev.mbanucu.phonerouter.core;

public final class Beta {
  public static int value() {
    return 2;
  }
}
JAVA
    cat > "$repo/test/dev/mbanucu/phonerouter/core/AlphaTest.java" <<'JAVA'
package dev.mbanucu.phonerouter.core;

public final class AlphaTest {
  public static void main(String[] args) {
    if (Alpha.value() != 1) {
      throw new AssertionError("alpha");
    }
    System.out.println("PASS AlphaTest");
  }
}
JAVA
    cat > "$repo/test/dev/mbanucu/phonerouter/core/BetaTest.java" <<'JAVA'
package dev.mbanucu.phonerouter.core;

public final class BetaTest {
  public static void main(String[] args) {
    if (Beta.value() != 2) {
      throw new AssertionError("beta");
    }
    System.out.println("PASS BetaTest");
  }
}
JAVA
    chmod +x "$repo/test.sh"

    expect_ok "fast tests default local run" \
        env -u CI -u GITHUB_ACTIONS "$repo/test.sh"
    grep -q 'compile: full' "$work/out" ||
        bad "fast tests default run did not report full compile"
    grep -q 'PASS AlphaTest' "$work/out" &&
        grep -q 'PASS BetaTest' "$work/out" ||
        bad "fast tests default run did not execute both tests"
    grep -q 'OK: 2 test class(es) passed' "$work/out" ||
        bad "fast tests default run did not report 2 classes"
    [ ! -e "$repo/out/coverage" ] ||
        bad "fast tests local default ran coverage without --coverage"

    expect_ok "fast tests cached compile" \
        env -u CI -u GITHUB_ACTIONS "$repo/test.sh" --fast
    grep -q 'compile: cached' "$work/out" ||
        bad "fast tests second run did not reuse compile cache"

    expect_ok "fast tests --only simple class" \
        env -u CI -u GITHUB_ACTIONS "$repo/test.sh" --fast --only BetaTest
    grep -q 'PASS BetaTest' "$work/out" &&
        ! grep -q 'PASS AlphaTest' "$work/out" ||
        bad "fast tests --only BetaTest ran the wrong classes"
    grep -q 'OK: 1 test class(es) passed' "$work/out" ||
        bad "fast tests --only BetaTest count wrong"

    expect_ok "fast tests --only area" \
        env -u CI -u GITHUB_ACTIONS "$repo/test.sh" --fast --only core
    grep -q 'PASS AlphaTest' "$work/out" &&
        grep -q 'PASS BetaTest' "$work/out" ||
        bad "fast tests --only core area did not run both classes"

    expect_ok "fast tests --only glob" \
        env -u CI -u GITHUB_ACTIONS "$repo/test.sh" --fast --only '*Beta*'
    grep -q 'PASS BetaTest' "$work/out" &&
        ! grep -q 'PASS AlphaTest' "$work/out" ||
        bad "fast tests --only glob ran the wrong classes"

    expect_fail_contains "fast tests --only no match" "no test classes match" \
        env -u CI -u GITHUB_ACTIONS "$repo/test.sh" --fast --only NoSuchTest
    expect_fail_contains "fast tests coverage partial rejected" "incompatible" \
        env -u CI -u GITHUB_ACTIONS "$repo/test.sh" --coverage --only BetaTest
    expect_fail_contains "fast tests conflicting modes" "cannot combine" \
        env -u CI -u GITHUB_ACTIONS "$repo/test.sh" --fast --coverage
    expect_fail_contains "fast tests CI default coverage partial rejected" "incompatible" \
        env CI=true "$repo/test.sh" --only BetaTest

    printf '\n// touched beta test\n' >> "$repo/test/dev/mbanucu/phonerouter/core/BetaTest.java"
    expect_ok "fast tests incremental test compile" \
        env -u CI -u GITHUB_ACTIONS "$repo/test.sh" --fast --only BetaTest
    grep -q 'compile: incremental (0 core, 1 test' "$work/out" ||
        bad "fast tests incremental test compile did not compile only the changed test: $(tr '\n' ' ' < "$work/out")"

    set +e
    env -u CI -u GITHUB_ACTIONS "$repo/test.sh" --bogus >"$work/out" 2>&1
    status=$?
    set -e
    [ "$status" -eq 2 ] || bad "fast tests unknown arg exit $status (want 2)"
    grep -q 'usage:' "$work/out" || bad "fast tests unknown arg did not print usage"

    expect_ok "fast tests parallel" \
        env -u CI -u GITHUB_ACTIONS "$repo/test.sh" --fast --parallel 2
    grep -q 'PASS AlphaTest' "$work/out" &&
        grep -q 'PASS BetaTest' "$work/out" ||
        bad "fast tests parallel did not run both classes"
    expect_fail_contains "fast tests parallel invalid" "parallel" \
        env -u CI -u GITHUB_ACTIONS "$repo/test.sh" --fast --parallel 0

    sed -i '/touched beta test/d' \
        "$repo/test/dev/mbanucu/phonerouter/core/BetaTest.java"
    expect_ok "fast tests restore cache baseline" \
        env -u CI -u GITHUB_ACTIONS "$repo/test.sh" --fast --only BetaTest
    git init -q -b main "$repo"
    git -C "$repo" config user.email test@example.com
    git -C "$repo" config user.name Test
    git -C "$repo" add .
    git -C "$repo" commit -qm base

    expect_fail_contains "fast tests --affected no changes" "no changed" \
        env -u CI -u GITHUB_ACTIONS "$repo/test.sh" --fast --affected

    git -C "$repo" checkout -q -b feature
    printf '\n// changed alpha\n' >> "$repo/app/src/dev/mbanucu/phonerouter/core/Alpha.java"
    git -C "$repo" add -A
    git -C "$repo" commit -qm "change alpha"
    expect_ok "fast tests --affected" \
        env -u CI -u GITHUB_ACTIONS "$repo/test.sh" --fast --affected
    grep -q 'PASS AlphaTest' "$work/out" &&
        ! grep -q 'PASS BetaTest' "$work/out" ||
        bad "fast tests --affected selected the wrong tests"
    grep -q 'compile: incremental (1 core, 1 test' "$work/out" ||
        bad "fast tests --affected core change did not compile incrementally: $(tr '\n' ' ' < "$work/out")"

    audit=$work/isolation-audit
    mkdir -p "$audit/dev/mbanucu/phonerouter/core"
    cat > "$audit/dev/mbanucu/phonerouter/core/ExitTest.java" <<'JAVA'
package dev.mbanucu.phonerouter.core;

public final class ExitTest {
  public static void main(String[] args) {
    System.exit(0);
  }
}
JAVA
    expect_fail_contains "isolation audit rejects System.exit" "System.exit" \
        python3 scripts/test_isolation_audit.py "$audit"
    expect_ok "isolation audit accepts clean tests" \
        python3 scripts/test_isolation_audit.py "$work/fast-tests-repo/test"
}

check_ci_wiring() {
    expect_ok "ci wiring check" python3 scripts/ci_wiring_check.py

    repo=$work/wiring-repo
    mkdir -p "$repo/.github" "$repo/scripts" "$repo/docs"
    cp -R .github/workflows "$repo/.github/workflows"
    cp -R docs/wiki "$repo/docs/wiki"
    cp -R test "$repo/test"
    cp test.sh format.sh "$repo/"
    mkdir -p "$repo/agent"
    cp agent/go.sum "$repo/agent/"
    cp scripts/verify-*.sh "$repo/scripts/"
    cp scripts/verify-*.py "$repo/scripts/"
    cp scripts/wiki_lint.py "$repo/scripts/"
    expect_ok "ci wiring check temp root" python3 scripts/ci_wiring_check.py "$repo"

    sed '/scripts\/verify-mdns\.sh/d' "$repo/.github/workflows/build.yml" \
        > "$repo/.github/workflows/build.yml.tmp"
    mv "$repo/.github/workflows/build.yml.tmp" "$repo/.github/workflows/build.yml"
    expect_fail_contains "ci wiring script missing from verify shards" "verify shard" \
        python3 scripts/ci_wiring_check.py "$repo"
    cp .github/workflows/build.yml "$repo/.github/workflows/build.yml"

    sed 's|needs: \[changes, verify-classes\]|needs: changes|' \
        "$repo/.github/workflows/build.yml" > "$repo/.github/workflows/build.yml.tmp"
    mv "$repo/.github/workflows/build.yml.tmp" "$repo/.github/workflows/build.yml"
    expect_fail_contains "ci wiring verify job without classes dependency" "verify-classes" \
        python3 scripts/ci_wiring_check.py "$repo"
    cp .github/workflows/build.yml "$repo/.github/workflows/build.yml"

    sed '/scripts\/verify-agent-candidates\.sh/a\              scripts/verify-cloudflared.sh' \
        "$repo/.github/workflows/build.yml" \
        > "$repo/.github/workflows/build.yml.tmp"
    mv "$repo/.github/workflows/build.yml.tmp" "$repo/.github/workflows/build.yml"
    expect_fail_contains "ci wiring excluded live script in shard" "live-network" \
        python3 scripts/ci_wiring_check.py "$repo"
    cp .github/workflows/build.yml "$repo/.github/workflows/build.yml"

    sed '/PHONE_ROUTER_CORE_CLASSES:/d' "$repo/.github/workflows/build.yml" \
        > "$repo/.github/workflows/build.yml.tmp"
    mv "$repo/.github/workflows/build.yml.tmp" "$repo/.github/workflows/build.yml"
    expect_fail_contains "ci wiring missing prebuilt classes env" "PHONE_ROUTER_CORE_CLASSES" \
        python3 scripts/ci_wiring_check.py "$repo"
    cp .github/workflows/build.yml "$repo/.github/workflows/build.yml"

    printf '\njavac DirectCompile.java\n' >> "$repo/scripts/verify-mdns.sh"
    expect_fail_contains "ci wiring direct javac in verify script" "verify-java.sh" \
        python3 scripts/ci_wiring_check.py "$repo"
    cp scripts/verify-mdns.sh "$repo/scripts/verify-mdns.sh"

    sed 's|actions/checkout@[0-9a-f]\{40\}|actions/checkout@v7|' \
        "$repo/.github/workflows/build.yml" > "$repo/.github/workflows/build.yml.tmp"
    mv "$repo/.github/workflows/build.yml.tmp" "$repo/.github/workflows/build.yml"
    expect_fail_contains "ci wiring tag-pinned action" "SHA" \
        python3 scripts/ci_wiring_check.py "$repo"
    cp .github/workflows/build.yml "$repo/.github/workflows/build.yml"

    sed 's|actions/setup-go@[0-9a-f]\{40\}|actions/setup-go@40f1582b2485089dde7abd97c1529aa768e1baff|' \
        "$repo/.github/workflows/quality.yml" > "$repo/.github/workflows/quality.yml.tmp"
    mv "$repo/.github/workflows/quality.yml.tmp" "$repo/.github/workflows/quality.yml"
    expect_fail_contains "ci wiring unaudited Node20 setup-go pin" "audited Node24" \
        python3 scripts/ci_wiring_check.py "$repo"
    cp .github/workflows/quality.yml "$repo/.github/workflows/quality.yml"

    sed 's|actions/cache@[0-9a-f]\{40\}|example/unaudited-action@0123456789abcdef0123456789abcdef01234567|' \
        "$repo/.github/workflows/build.yml" > "$repo/.github/workflows/build.yml.tmp"
    mv "$repo/.github/workflows/build.yml.tmp" "$repo/.github/workflows/build.yml"
    expect_fail_contains "ci wiring unaudited action repo" "audited Node24" \
        python3 scripts/ci_wiring_check.py "$repo"
    cp .github/workflows/build.yml "$repo/.github/workflows/build.yml"

    sed 's|python3 scripts/wiki_lint.py|true|' \
        "$repo/.github/workflows/quality.yml" > "$repo/.github/workflows/quality.yml.tmp"
    mv "$repo/.github/workflows/quality.yml.tmp" "$repo/.github/workflows/quality.yml"
    expect_fail_contains "ci wiring unwired wiki lint" "wiki_lint" \
        python3 scripts/ci_wiring_check.py "$repo"
    cp .github/workflows/quality.yml "$repo/.github/workflows/quality.yml"

    sed '/actions\/cache@/d' \
        "$repo/.github/workflows/quality.yml" > "$repo/.github/workflows/quality.yml.tmp"
    mv "$repo/.github/workflows/quality.yml.tmp" "$repo/.github/workflows/quality.yml"
    expect_fail_contains "ci wiring missing format cache step" "google-java-format jar cache" \
        python3 scripts/ci_wiring_check.py "$repo"
    cp .github/workflows/quality.yml "$repo/.github/workflows/quality.yml"

    sed 's|-2\.0\.0-|-9.9.9-|' \
        "$repo/.github/workflows/quality.yml" > "$repo/.github/workflows/quality.yml.tmp"
    mv "$repo/.github/workflows/quality.yml.tmp" "$repo/.github/workflows/quality.yml"
    expect_fail_contains "ci wiring stale format cache key" "version 2.0.0" \
        python3 scripts/ci_wiring_check.py "$repo"
    cp .github/workflows/quality.yml "$repo/.github/workflows/quality.yml"

    sed '0,/0\.8\.16-/s//9.9.9-/' \
        "$repo/.github/workflows/build.yml" > "$repo/.github/workflows/build.yml.tmp"
    mv "$repo/.github/workflows/build.yml.tmp" "$repo/.github/workflows/build.yml"
    expect_fail_contains "ci wiring stale jacoco cache key" "version 0.8.16" \
        python3 scripts/ci_wiring_check.py "$repo"
    cp .github/workflows/build.yml "$repo/.github/workflows/build.yml"

    sed 's|cache: true|cache: false|' \
        "$repo/.github/workflows/quality.yml" > "$repo/.github/workflows/quality.yml.tmp"
    mv "$repo/.github/workflows/quality.yml.tmp" "$repo/.github/workflows/quality.yml"
    expect_fail_contains "ci wiring disabled Go cache" "setup-go" \
        python3 scripts/ci_wiring_check.py "$repo"
    cp .github/workflows/quality.yml "$repo/.github/workflows/quality.yml"

    sed 's|cache-dependency-path: agent/go.sum|cache-dependency-path: wrong/go.sum|' \
        "$repo/.github/workflows/quality.yml" > "$repo/.github/workflows/quality.yml.tmp"
    mv "$repo/.github/workflows/quality.yml.tmp" "$repo/.github/workflows/quality.yml"
    expect_fail_contains "ci wiring wrong Go cache dependency path" "cache-dependency-path" \
        python3 scripts/ci_wiring_check.py "$repo"
    cp .github/workflows/quality.yml "$repo/.github/workflows/quality.yml"

    sed '/dorny\/paths-filter@/d' \
        "$repo/.github/workflows/build.yml" > "$repo/.github/workflows/build.yml.tmp"
    mv "$repo/.github/workflows/build.yml.tmp" "$repo/.github/workflows/build.yml"
    expect_fail_contains "ci wiring missing docs path filter action" "dorny/paths-filter" \
        python3 scripts/ci_wiring_check.py "$repo"
    cp .github/workflows/build.yml "$repo/.github/workflows/build.yml"

    sed "s|- '!docs/\*\*'|- '!doc/**'|" \
        "$repo/.github/workflows/build.yml" > "$repo/.github/workflows/build.yml.tmp"
    mv "$repo/.github/workflows/build.yml.tmp" "$repo/.github/workflows/build.yml"
    expect_fail_contains "ci wiring docs path filter wrong exclusion" "code filter must match" \
        python3 scripts/ci_wiring_check.py "$repo"
    cp .github/workflows/build.yml "$repo/.github/workflows/build.yml"

    sed '/predicate-quantifier:/d' \
        "$repo/.github/workflows/build.yml" > "$repo/.github/workflows/build.yml.tmp"
    mv "$repo/.github/workflows/build.yml.tmp" "$repo/.github/workflows/build.yml"
    expect_fail_contains "ci wiring docs path filter quantifier" "predicate-quantifier" \
        python3 scripts/ci_wiring_check.py "$repo"
    cp .github/workflows/build.yml "$repo/.github/workflows/build.yml"

    sed '0,/^    needs: changes$/s///' \
        "$repo/.github/workflows/build.yml" > "$repo/.github/workflows/build.yml.tmp"
    mv "$repo/.github/workflows/build.yml.tmp" "$repo/.github/workflows/build.yml"
    expect_fail_contains "ci wiring test job skips path filter dependency" "test job must depend on changes" \
        python3 scripts/ci_wiring_check.py "$repo"
    cp .github/workflows/build.yml "$repo/.github/workflows/build.yml"

    sed '0,/^    if: \${{ always() }}$/s///' \
        "$repo/.github/workflows/build.yml" > "$repo/.github/workflows/build.yml.tmp"
    mv "$repo/.github/workflows/build.yml.tmp" "$repo/.github/workflows/build.yml"
    expect_fail_contains "ci wiring required job may hang when changes fails" "must keep running" \
        python3 scripts/ci_wiring_check.py "$repo"
    cp .github/workflows/build.yml "$repo/.github/workflows/build.yml"

    sed 's|if: \${{ needs.changes.outputs.code != '\''false'\'' }}|if: false|' \
        "$repo/.github/workflows/build.yml" > "$repo/.github/workflows/build.yml.tmp"
    mv "$repo/.github/workflows/build.yml.tmp" "$repo/.github/workflows/build.yml"
    expect_fail_contains "ci wiring heavy steps run unconditionally" "run heavy steps when code != 'false'" \
        python3 scripts/ci_wiring_check.py "$repo"
    cp .github/workflows/build.yml "$repo/.github/workflows/build.yml"

    sed '/^  verify-classes:/,/^  verify:/{/^    if: \${{ always() }}$/d}' \
        "$repo/.github/workflows/build.yml" > "$repo/.github/workflows/build.yml.tmp"
    mv "$repo/.github/workflows/build.yml.tmp" "$repo/.github/workflows/build.yml"
    expect_fail_contains "ci wiring verify-classes ignores docs filter" "verify-classes job must gate with always()" \
        python3 scripts/ci_wiring_check.py "$repo"
    cp .github/workflows/build.yml "$repo/.github/workflows/build.yml"

    sed '/^  verify-classes:/,/^  verify:/{/^    needs: changes$/d}' \
        "$repo/.github/workflows/build.yml" > "$repo/.github/workflows/build.yml.tmp"
    mv "$repo/.github/workflows/build.yml.tmp" "$repo/.github/workflows/build.yml"
    expect_fail_contains "ci wiring verify-classes missing path filter dependency" "verify-classes job must depend on changes" \
        python3 scripts/ci_wiring_check.py "$repo"
    cp .github/workflows/build.yml "$repo/.github/workflows/build.yml"

    sed '/^  merge_group:$/d' "$repo/.github/workflows/build.yml" \
        > "$repo/.github/workflows/build.yml.tmp"
    mv "$repo/.github/workflows/build.yml.tmp" "$repo/.github/workflows/build.yml"
    expect_fail_contains "ci wiring build missing merge_group trigger" "merge_group" \
        python3 scripts/ci_wiring_check.py "$repo"
    cp .github/workflows/build.yml "$repo/.github/workflows/build.yml"

    sed '/^  merge_group:$/d' "$repo/.github/workflows/quality.yml" \
        > "$repo/.github/workflows/quality.yml.tmp"
    mv "$repo/.github/workflows/quality.yml.tmp" "$repo/.github/workflows/quality.yml"
    expect_fail_contains "ci wiring quality missing merge_group trigger" "merge_group" \
        python3 scripts/ci_wiring_check.py "$repo"
    cp .github/workflows/quality.yml "$repo/.github/workflows/quality.yml"

    sed '/^  merge_group:$/d' "$repo/.github/workflows/conventional-commits.yml" \
        > "$repo/.github/workflows/conventional-commits.yml.tmp"
    mv "$repo/.github/workflows/conventional-commits.yml.tmp" "$repo/.github/workflows/conventional-commits.yml"
    expect_fail_contains "ci wiring conventional missing merge_group trigger" "merge_group" \
        python3 scripts/ci_wiring_check.py "$repo"
    cp .github/workflows/conventional-commits.yml "$repo/.github/workflows/conventional-commits.yml"

    sed 's|name: verify (\${{ matrix.shard }})|name: verify|' \
        "$repo/.github/workflows/build.yml" > "$repo/.github/workflows/build.yml.tmp"
    mv "$repo/.github/workflows/build.yml.tmp" "$repo/.github/workflows/build.yml"
    expect_fail_contains "ci wiring verify job lacks stable shard check name" "stable required check name" \
        python3 scripts/ci_wiring_check.py "$repo"
    cp .github/workflows/build.yml "$repo/.github/workflows/build.yml"

    sed '/^  verify-classes:/,/^  verify:/{/if: \${{ needs.changes.outputs.code == '\''false'\'' }}/d}' \
        "$repo/.github/workflows/build.yml" > "$repo/.github/workflows/build.yml.tmp"
    mv "$repo/.github/workflows/build.yml.tmp" "$repo/.github/workflows/build.yml"
    expect_fail_contains "ci wiring verify-classes missing docs-only skip" "verify-classes job must report success" \
        python3 scripts/ci_wiring_check.py "$repo"
    cp .github/workflows/build.yml "$repo/.github/workflows/build.yml"

    sed '/^  verify:/,/^  coverage-history:/{/if: \${{ needs.changes.outputs.code == '\''false'\'' }}/d}' \
        "$repo/.github/workflows/build.yml" > "$repo/.github/workflows/build.yml.tmp"
    mv "$repo/.github/workflows/build.yml.tmp" "$repo/.github/workflows/build.yml"
    expect_fail_contains "ci wiring verify shards missing docs-only skip" "verify job must report success" \
        python3 scripts/ci_wiring_check.py "$repo"
    cp .github/workflows/build.yml "$repo/.github/workflows/build.yml"

    sed '/^  verify:/,/^  coverage-history:/{/needs.changes.outputs.code != '\''false'\''/d}' \
        "$repo/.github/workflows/build.yml" > "$repo/.github/workflows/build.yml.tmp"
    mv "$repo/.github/workflows/build.yml.tmp" "$repo/.github/workflows/build.yml"
    expect_fail_contains "ci wiring verify shard heavy steps ungated" "verify job must run heavy steps when code != 'false'" \
        python3 scripts/ci_wiring_check.py "$repo"
    cp .github/workflows/build.yml "$repo/.github/workflows/build.yml"

    sed 's|github.event_name == '\''merge_group'\''|false|' \
        "$repo/.github/workflows/quality.yml" > "$repo/.github/workflows/quality.yml.tmp"
    mv "$repo/.github/workflows/quality.yml.tmp" "$repo/.github/workflows/quality.yml"
    expect_fail_contains "ci wiring test-presence skips merge_group" "test-presence" \
        python3 scripts/ci_wiring_check.py "$repo"
    cp .github/workflows/quality.yml "$repo/.github/workflows/quality.yml"

    sed '/if \[ "\$EVENT_NAME" = "merge_group" \]; then/,+3d' \
        "$repo/.github/workflows/conventional-commits.yml" > "$repo/.github/workflows/conventional-commits.yml.tmp"
    mv "$repo/.github/workflows/conventional-commits.yml.tmp" "$repo/.github/workflows/conventional-commits.yml"
    expect_fail_contains "ci wiring conventional merge_group does not report success" "conventional-commits" \
        python3 scripts/ci_wiring_check.py "$repo"
    cp .github/workflows/conventional-commits.yml "$repo/.github/workflows/conventional-commits.yml"

    printf 'final class UnwiredVerify {}\n' > "$repo/test/dev/mbanucu/phonerouter/core/UnwiredVerify.java"
    expect_fail_contains "ci wiring unclassified Verify class" "UnwiredVerify" \
        python3 scripts/ci_wiring_check.py "$repo"
    rm "$repo/test/dev/mbanucu/phonerouter/core/UnwiredVerify.java"

    printf '\nclass SleepFixture { void run() throws Exception { Thread.sleep(10L); } }\n' \
        >> "$repo/test/dev/mbanucu/phonerouter/core/agent/SupervisedModeVerify.java"
    expect_fail_contains "ci wiring fixed numeric Java verify sleep" "fixed numeric sleep" \
        python3 scripts/ci_wiring_check.py "$repo"
    cp test/dev/mbanucu/phonerouter/core/agent/SupervisedModeVerify.java \
        "$repo/test/dev/mbanucu/phonerouter/core/agent/SupervisedModeVerify.java"

    printf '\ntime.sleep(0.5)\n' >> "$repo/scripts/verify-command-channel.py"
    expect_fail_contains "ci wiring fixed numeric Python verify sleep" "fixed numeric sleep" \
        python3 scripts/ci_wiring_check.py "$repo"
    cp scripts/verify-command-channel.py "$repo/scripts/verify-command-channel.py"

    printf '\n./test.sh\n' >> "$repo/scripts/verify-coverage-trend.sh"
    expect_fail_contains "ci wiring coverage-trend reruns test suite" "must not rerun ./test.sh" \
        python3 scripts/ci_wiring_check.py "$repo"
    cp scripts/verify-coverage-trend.sh "$repo/scripts/verify-coverage-trend.sh"

    sed '/^\.\/test\.sh --coverage$/d' "$repo/scripts/verify-coverage.sh" \
        > "$repo/scripts/verify-coverage.sh.tmp"
    mv "$repo/scripts/verify-coverage.sh.tmp" "$repo/scripts/verify-coverage.sh"
    expect_fail_contains "ci wiring coverage verifier skips test.sh" "must run ./test.sh --coverage" \
        python3 scripts/ci_wiring_check.py "$repo"
    cp scripts/verify-coverage.sh "$repo/scripts/verify-coverage.sh"

    sed 's|\./test\.sh --coverage|./test.sh|' "$repo/.github/workflows/build.yml" \
        > "$repo/.github/workflows/build.yml.tmp"
    mv "$repo/.github/workflows/build.yml.tmp" "$repo/.github/workflows/build.yml"
    expect_fail_contains "ci wiring test job drops coverage" "coverage" \
        python3 scripts/ci_wiring_check.py "$repo"
    cp .github/workflows/build.yml "$repo/.github/workflows/build.yml"

    sed 's|\./test\.sh --coverage|./test.sh|' "$repo/scripts/verify-coverage.sh" \
        > "$repo/scripts/verify-coverage.sh.tmp"
    mv "$repo/scripts/verify-coverage.sh.tmp" "$repo/scripts/verify-coverage.sh"
    expect_fail_contains "ci wiring coverage verifier drops coverage" "coverage" \
        python3 scripts/ci_wiring_check.py "$repo"
    cp scripts/verify-coverage.sh "$repo/scripts/verify-coverage.sh"
}

check_coverage_gate
check_wiki_log_index
check_wiki_lint
check_use_case_svgs
check_coverage_history
check_architecture_gate
check_format_script
check_release_variant
check_install_script
check_missing_binary_skips
check_test_presence
check_verify_java_env
check_fast_tests
check_ci_wiring

if [ "$failures" -ne 0 ]; then
    echo "FAIL verify-ci-gates: $failures check(s) failed" >&2
    exit 1
fi
echo "PASS verify-ci-gates"
