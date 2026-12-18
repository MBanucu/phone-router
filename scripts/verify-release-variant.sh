#!/bin/sh
# Builds both APK variants and checks the manifest debuggable flag:
# release must not be debuggable; debug must stay debuggable for adb run-as.
set -eu

here=$(cd "$(dirname "$0")/.." && pwd)
cd "$here"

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

debuggable_attr() {
    "$aapt" dump xmltree "$1" AndroidManifest.xml | grep 'android:debuggable' || true
}

./build.sh release
release_attr=$(debuggable_attr out/phone-router.apk)
case "$release_attr" in
    *0xffffffff*|*true*)
        echo "FAIL: release APK is debuggable: $release_attr" >&2
        exit 1
        ;;
esac
if "$aapt" dump badging out/phone-router.apk | grep -q '^application-debuggable'; then
    echo "FAIL: release APK badging says application-debuggable" >&2
    exit 1
fi
echo "release APK debuggable: absent/false"

./build.sh debug
debug_attr=$(debuggable_attr out/phone-router-debug.apk)
case "$debug_attr" in
    *0xffffffff*|*true*) ;;
    *)
        echo "FAIL: debug APK is not debuggable: ${debug_attr:-<absent>}" >&2
        exit 1
        ;;
esac
echo "debug APK debuggable: true"
echo "PASS verify-release-variant"
