#!/bin/sh
# Verifies the tailscale serve runner live against a dummy loopback service, or
# reports the missing tailscale binary with the userspace/proot install path.
set -eu

here=$(cd "$(dirname "$0")/.." && pwd)
cd "$here"

if ! command -v tailscale >/dev/null 2>&1; then
    echo "tailscale binary missing; install: pkg install tailscale (Termux) or"
    echo "https://tailscale.com/download, then run tailscaled --tun=userspace-networking"
    echo "with a socket such as \$HOME/tailscaled.sock and log in"
    exit 77
fi
tailscale version

socket=${TAILSCALE_SOCKET:-}
if [ -z "$socket" ] && [ -S "$HOME/tailscaled.sock" ]; then
    socket="$HOME/tailscaled.sock"
fi
if [ -n "$socket" ]; then
    echo "SOCKET $socket"
fi

work=$(mktemp -d "${TMPDIR:-/tmp}/phone-router-tailscale.XXXXXX")
trap 'rm -rf "$work"' EXIT
mkdir -p "$work/classes"

core_sources=$(find app/src/dev/mbanucu/phonerouter/core -name '*.java' -type f | sort)
verify_source=test/dev/mbanucu/phonerouter/core/tunnel/TailscaleServeLiveVerify.java

# shellcheck disable=SC2086
javac --release 17 -d "$work/classes" $core_sources "$verify_source"
java -cp "$work/classes" dev.mbanucu.phonerouter.core.tunnel.TailscaleServeLiveVerify "$socket"
