#!/bin/sh
# Verifies phone-managed service config -> supervisor starts a live cloudflared tunnel
# -> endpoint is registered -> /_resolve returns the live endpoint and it serves the dummy service.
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

work=$(mktemp -d "${TMPDIR:-/tmp}/phone-router-supervisor.XXXXXX")
trap 'rm -rf "$work"' EXIT

verify_sources=$(find test/dev/mbanucu/phonerouter/core/sql test/dev/mbanucu/phonerouter/core/tunnel \
  -name 'SqliteCliDatabase.java' -o -name 'SupervisorLiveVerify.java' | sort)

load_core_classes "$work"
# shellcheck disable=SC2086
compile_verify_sources "$work" $verify_sources
java -cp "$classpath" dev.mbanucu.phonerouter.core.tunnel.SupervisorLiveVerify
