#!/bin/sh
# Verifies the cloudflared runner live against a dummy local HTTP service, or
# reports the missing binary with the install path.
set -eu

here=$(cd "$(dirname "$0")/.." && pwd)
cd "$here"

if ! command -v cloudflared >/dev/null 2>&1; then
    echo "cloudflared binary missing; install: pkg install cloudflared (Termux) or"
    echo "https://developers.cloudflare.com/cloudflare-one/connections/connect-networks/downloads/"
    exit 77
fi
cloudflared --version

work=$(mktemp -d "${TMPDIR:-/tmp}/phone-router-cloudflared.XXXXXX")
trap 'rm -rf "$work"' EXIT
mkdir -p "$work/classes"

core_sources=$(find app/src/dev/mbanucu/phonerouter/core -name '*.java' -type f | sort)
verify_source=test/dev/mbanucu/phonerouter/core/tunnel/CloudflaredLiveVerify.java

# shellcheck disable=SC2086
javac --release 17 -d "$work/classes" $core_sources "$verify_source"
java -cp "$work/classes" dev.mbanucu.phonerouter.core.tunnel.CloudflaredLiveVerify
