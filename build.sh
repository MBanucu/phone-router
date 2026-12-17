#!/bin/sh
# Builds out/phone-router.apk with the vendored termux-apkbuild tool.
set -eu

here=$(cd "$(dirname "$0")" && pwd)
cd "$here"
mkdir -p out

exec "$here/bin/apkbuild" apk \
    --manifest app/AndroidManifest.xml \
    --sources app/src \
    --res app/res \
    --out out/phone-router.apk \
    --min-sdk 26 --target-sdk 35 \
    --version-code 1 --version-name 1.0
