#!/bin/sh
# Builds the APK, backs up app data, verifies signing/version safety, installs
# it over the existing app preserving data, launches it, and checks the process.
# Usage: ./install.sh [release|debug]   (default: release)
# Never uninstalls or clears app data; refuses instead of risking data loss.
set -eu

package=dev.mbanucu.phonerouter
component=$package/.MainActivity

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

fail() {
    echo "error: $*" >&2
    exit 1
}

warn() {
    echo "warning: $*" >&2
}

adb_cmd() {
    adb -s "$device" "$@"
}

adb_state=$(adb_cmd get-state 2>/dev/null || true)
[ "$adb_state" = "device" ] ||
    fail "adb device $device is not ready (state: ${adb_state:-none})"

./build.sh "$variant"
[ -s "$apk" ] || fail "missing or empty APK: $apk"

work=$(mktemp -d "${TMPDIR:-/tmp}/phone-router-install.XXXXXX")
trap 'rm -rf "$work"' EXIT

find_tool() {
    name=$1
    path=$(command -v "$name" 2>/dev/null || true)
    [ -n "$path" ] || fail "missing $name; install it or add it to PATH"
    printf '%s\n' "$path"
}

signer_digests() {
    "$apksigner" verify --print-certs "$1" |
        sed -n 's/^.*certificate SHA-256 digest: //p' |
        tr 'A-F' 'a-f' |
        sort -u
}

installed=0
installed_version=""
installed_first=""
installed_debug=0
backup_path=""

pkg_path=$(adb_cmd shell pm path "$package" 2>/dev/null | tr -d '\r' |
    sed -n 's/^package://p' | head -n1 || true)
if [ -n "$pkg_path" ]; then
    installed=1
    package_info=$(adb_cmd shell dumpsys package "$package" | tr -d '\r')
    installed_version=$(printf '%s\n' "$package_info" |
        sed -n 's/^ *versionCode=\([0-9][0-9]*\).*/\1/p' | head -n1)
    [ -n "$installed_version" ] ||
        fail "cannot read installed versionCode for $package"
    installed_first=$(printf '%s\n' "$package_info" |
        sed -n 's/^ *firstInstallTime=\(.*\)$/\1/p' | head -n1)
    [ -n "$installed_first" ] ||
        fail "cannot read installed firstInstallTime for $package"
    package_flags=$(printf '%s\n' "$package_info" |
        sed -n 's/^ *pkgFlags=\[\(.*\)\].*/\1/p' | head -n1)
    case " $package_flags " in
        *" DEBUGGABLE "*) installed_debug=1 ;;
        *) installed_debug=0 ;;
    esac

    apksigner=$(find_tool apksigner)
    new_signers=$(signer_digests "$apk")
    [ -n "$new_signers" ] || fail "cannot read signer from $apk"
    adb_cmd pull "$pkg_path" "$work/installed.apk" >/dev/null 2>&1 ||
        fail "cannot read installed APK for $package from $device"
    old_signers=$(signer_digests "$work/installed.apk")
    [ -n "$old_signers" ] || fail "cannot read signer from installed $package APK"
    if [ "$new_signers" != "$old_signers" ]; then
        fail "installed $package is signed by a different signing key; uninstalling to change keys would wipe domain/routes/tokens, so refusing to install. Build with the installed KEYSTORE and retry."
    fi

    aapt=$(find_tool aapt)
    apk_version=$("$aapt" dump badging "$apk" |
        sed -n "s/^package:.*versionCode='\([0-9][0-9]*\)'.*/\1/p" | head -n1)
    [ -n "$apk_version" ] || fail "cannot read APK versionCode from $apk"
    if [ "$apk_version" -lt "$installed_version" ]; then
        fail "APK versionCode $apk_version is lower than installed versionCode $installed_version; refusing downgrade to avoid data loss"
    fi

    requested_debug=0
    if [ "$variant" = "debug" ]; then
        requested_debug=1
    fi
    if [ "$installed_debug" -ne "$requested_debug" ]; then
        if [ "$installed_debug" -eq 1 ]; then
            from=debug
            to=release
        else
            from=release
            to=debug
        fi
        warn "switching $package from $from to $to; same signing key, app data will be preserved after backup"
    fi
fi

if [ "$installed" -eq 1 ]; then
    adb_cmd shell am force-stop "$package" >/dev/null 2>&1 ||
        fail "cannot stop $package before backup"
    backup_dir=${PHONE_ROUTER_BACKUP_DIR:-out/backups}
    mkdir -p "$backup_dir"
    chmod 700 "$backup_dir"
    stamp=$(date -u +%Y%m%dT%H%M%SZ)
    archive="$work/backup.tmp"
    if adb_cmd exec-out run-as "$package" tar -cf - . >"$archive" 2>/dev/null &&
        [ -s "$archive" ] && tar -tf "$archive" >/dev/null 2>&1; then
        backup_path="$backup_dir/$package-$variant-$stamp-$$.tar"
    else
        : > "$archive"
        warn "app is not debuggable (release build); confirm the backup prompt on the phone"
        if ! adb_cmd backup -f "$archive" -noapk "$package"; then
            rm -f "$archive"
            fail "could not back up app data; refusing to install without a backup (data-loss risk)"
        fi
        if [ ! -s "$archive" ] ||
            [ "$(sed -n '1p' "$archive" 2>/dev/null || true)" != "ANDROID BACKUP" ]; then
            rm -f "$archive"
            fail "backup was empty or canceled; refusing to install without a backup (data-loss risk)"
        fi
        backup_path="$backup_dir/$package-$variant-$stamp-$$.ab"
    fi
    mv "$archive" "$backup_path"
    chmod 600 "$backup_path"
    echo "backup: $backup_path (contains app data and secrets; out/ is ignored)"
fi

adb_cmd install -r --no-incremental "$apk"

if [ "$installed" -eq 1 ]; then
    new_info=$(adb_cmd shell dumpsys package "$package" | tr -d '\r')
    new_first=$(printf '%s\n' "$new_info" |
        sed -n 's/^ *firstInstallTime=\(.*\)$/\1/p' | head -n1)
    if [ -z "$new_first" ] || [ "$new_first" != "$installed_first" ]; then
        fail "firstInstallTime changed from '$installed_first' to '${new_first:-unknown}'; app data may have been wiped. Backup: $backup_path"
    fi
fi

adb_cmd shell am start -n "$component"
pids=$(adb_cmd shell pidof "$package" | tr -d '\r')
[ -n "$pids" ] || { echo "error: $package is not running" >&2; exit 1; }
printf '%s\n' "$pids"
