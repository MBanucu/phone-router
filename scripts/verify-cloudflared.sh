#!/bin/sh
# Verifies the cloudflared runner live against a dummy local HTTP service, or
# reports the missing binary with the install path.
set -eu

here=$(cd "$(dirname "$0")/.." && pwd)
cd "$here"

. scripts/verify-java.sh

if ! command -v cloudflared >/dev/null 2>&1; then
    echo "cloudflared binary missing; install: pkg install cloudflared (Termux) or"
    echo "https://developers.cloudflare.com/cloudflare-one/connections/connect-networks/downloads/"
    exit 77
fi
cloudflared --version

work=$(mktemp -d "${TMPDIR:-/tmp}/phone-router-cloudflared.XXXXXX")
trap 'rm -rf "$work"' EXIT

verify_source=test/dev/mbanucu/phonerouter/core/tunnel/CloudflaredLiveVerify.java

load_core_classes "$work"
compile_verify_sources "$work" "$verify_source"
java -cp "$classpath" dev.mbanucu.phonerouter.core.tunnel.CloudflaredLiveVerify
