#!/bin/sh
# Builds the APK, installs it on the phone, launches it, and checks the process.
# Usage: ./install.sh [release|debug]   (default: release)
set -eu

variant=${1:-release}
case "$variant" in
    release) apk=out/phone-router.apk ;;
    debug) apk=out/phone-router-debug.apk ;;
    *) echo "usage: $0 [release|debug]" >&2; exit 2 ;;
esac

here=$(cd "$(dirname "$0")" && pwd)
cd "$here"

# The phone is reachable over wireless adb at 127.0.0.1:5555 on this device.
device=${ANDROID_SERIAL:-127.0.0.1:5555}

./build.sh "$variant"

adb -s "$device" install -r "$apk"
adb -s "$device" shell am start -n dev.mbanucu.phonerouter/.MainActivity

pids=$(adb -s "$device" shell pidof dev.mbanucu.phonerouter | tr -d '\r')
[ -n "$pids" ] || { echo "error: dev.mbanucu.phonerouter is not running" >&2; exit 1; }
printf '%s\n' "$pids"
