#!/bin/sh
# Verifies the tick-driven mDNS advertisement lifecycle with a fake registrar:
# directory + shortcut records appear while hotspot/LAN is up, withdraw when it
# goes down, and re-register when it returns. On a laptop on the phone hotspot,
# confirm the live Android NsdManager records with:
#   avahi-browse -rt _phone-router._tcp
# (macOS equivalent: dns-sd -B _phone-router._tcp)
set -eu

here=$(cd "$(dirname "$0")/.." && pwd)
cd "$here"

work=$(mktemp -d "${TMPDIR:-/tmp}/phone-router-mdns.XXXXXX")
trap 'rm -rf "$work"' EXIT
mkdir -p "$work/classes"

core_sources=$(find app/src/dev/mbanucu/phonerouter/core -name '*.java' -type f | sort)
verify_sources="test/dev/mbanucu/phonerouter/core/shortcut/MdnsAdvertisementTestSupport.java
test/dev/mbanucu/phonerouter/core/shortcut/MdnsAdvertisementVerify.java"

# shellcheck disable=SC2086
javac --release 17 -d "$work/classes" $core_sources $verify_sources
java -cp "$work/classes" dev.mbanucu.phonerouter.core.shortcut.MdnsAdvertisementVerify \
  | tee "$work/verify.out"

grep -q '^registered _phone-router._tcp instance=phone-router port=8787 txt={role=directory}' \
  "$work/verify.out"
grep -q '^registered _phone-router._tcp instance=phone-router-herdr port=7681 txt={role=service, service=herdr}' \
  "$work/verify.out"
grep -q '^unregistered _phone-router._tcp instance=phone-router-herdr' "$work/verify.out"
grep -q '^PASS MdnsAdvertisementVerify' "$work/verify.out"

echo "Verify on a laptop on the phone hotspot:"
echo "  avahi-browse -rt _phone-router._tcp"
echo "  # macOS: dns-sd -B _phone-router._tcp"
echo "PASS verify-mdns"
