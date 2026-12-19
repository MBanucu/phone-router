#!/bin/sh
# Builds the phone-router APK with the vendored termux-apkbuild tool.
# Usage: ./build.sh [release|debug]   (default: release)
set -eu

variant=${1:-release}
case "$variant" in
    release|debug) ;;
    *) echo "usage: $0 [release|debug]" >&2; exit 2 ;;
esac

here=$(cd "$(dirname "$0")" && pwd)
cd "$here"
mkdir -p out

# Release and debug must share one persistent signing key so updating an
# existing install never needs a data-wiping uninstall. When KEYSTORE is
# unset, apkbuild lazily creates $HOME/.android/debug.keystore on first use;
# pin it explicitly once present (and leave it unset so apkbuild can create it).
if [ -z "${KEYSTORE:-}" ] && [ -f "$HOME/.android/debug.keystore" ]; then
    KEYSTORE=$HOME/.android/debug.keystore
    export KEYSTORE
fi
export KEYSTORE_PASSWORD=${KEYSTORE_PASSWORD:-android}
export KEY_ALIAS=${KEY_ALIAS:-androiddebugkey}
export KEY_PASSWORD=${KEY_PASSWORD:-$KEYSTORE_PASSWORD}

manifest=app/AndroidManifest.xml
apk=out/phone-router.apk
if [ "$variant" = debug ]; then
    # Debug builds stay debuggable so adb run-as can edit prefs on the phone.
    manifest=out/AndroidManifest-debug.xml
    apk=out/phone-router-debug.apk
    sed 's|<application|<application android:debuggable="true"|' \
        app/AndroidManifest.xml > "$manifest"
fi

exec "$here/bin/apkbuild" apk \
    --manifest "$manifest" \
    --sources app/src \
    --res app/res \
    --out "$apk" \
    --min-sdk 26 --target-sdk 35 \
    --version-code 1 --version-name 1.0
