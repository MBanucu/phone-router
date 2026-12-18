#!/bin/sh
# Builds both APK variants and checks the manifest debuggable flag:
# release must not be debuggable; debug must stay debuggable for adb run-as.
set -eu

here=$(cd "$(dirname "$0")/.." && pwd)
cd "$here"

fail() {
    echo "FAIL: $*" >&2
    exit 1
}

find_aapt() {
    if command -v aapt >/dev/null 2>&1; then
        command -v aapt
        return
    fi
    for root in "${ANDROID_HOME:-}" "${ANDROID_SDK_ROOT:-}" \
        /usr/local/lib/android/sdk "$HOME/android-sdk"; do
        [ -n "$root" ] || continue
        for candidate in "$root"/build-tools/*/aapt; do
            [ -x "$candidate" ] || continue
            printf '%s\n' "$candidate"
            return
        done
    done
    echo "error: aapt not found (set ANDROID_HOME or install aapt)" >&2
    exit 1
}

aapt=$(find_aapt)

require_apk() {
    [ -s "$1" ] || fail "missing or empty APK: $1"
}

manifest_tree() {
    if ! "$aapt" dump xmltree "$1" AndroidManifest.xml > "$2" 2> "$2.err"; then
        cat "$2.err" >&2 || true
        fail "cannot read AndroidManifest.xml from $1 (broken APK)"
    fi
}

badging() {
    if ! "$aapt" dump badging "$1" > "$2" 2> "$2.err"; then
        cat "$2.err" >&2 || true
        fail "cannot dump badging from $1 (broken APK)"
    fi
    grep -q '^package: name=' "$2" ||
        fail "badging from $1 has no package name (broken APK)"
}

debuggable_attr() {
    manifest_tree "$1" "$2"
    grep 'android:debuggable' "$2" || true
}

work=$(mktemp -d "${TMPDIR:-/tmp}/phone-router-release-variant.XXXXXX")
trap 'rm -rf "$work"' EXIT

./build.sh release
require_apk out/phone-router.apk
release_manifest=$work/release-manifest.txt
release_attr=$(debuggable_attr out/phone-router.apk "$release_manifest")
badging out/phone-router.apk "$work/release-badging.txt"
case "$release_attr" in
    "")
        ;;
    *")0xffffffff"*|*"=true"*|*")0x1"*)
        fail "release APK is debuggable: $release_attr"
        ;;
    *")0x0"*|*"=false"*)
        echo "release APK debuggable: false"
        ;;
    *)
        fail "unrecognized release debuggable attribute: $release_attr"
        ;;
esac
if grep -q '^application-debuggable' "$work/release-badging.txt"; then
    fail "release APK badging says application-debuggable"
fi
printf 'release APK debuggable: %s\n' "${release_attr:-absent/false}"

./build.sh debug
require_apk out/phone-router-debug.apk
debug_manifest=$work/debug-manifest.txt
debug_attr=$(debuggable_attr out/phone-router-debug.apk "$debug_manifest")
badging out/phone-router-debug.apk "$work/debug-badging.txt"
case "$debug_attr" in
    *")0xffffffff"*|*"=true"*) ;;
    *)
        fail "debug APK is not debuggable: ${debug_attr:-<absent>}"
        ;;
esac
echo "debug APK debuggable: true"
echo "PASS verify-release-variant"
