#!/bin/sh
# Verifies ACK handover wiring: two /_events subscribers receive endpoint.changed,
# ACK over the socket, and the server retires the old endpoint; a missing ACK
# retires at the deadline with the missing subscriber reported.
set -eu

here=$(cd "$(dirname "$0")/.." && pwd)
cd "$here"

. scripts/verify-java.sh

work=$(mktemp -d "${TMPDIR:-/tmp}/phone-router-handover.XXXXXX")
server_pid=
cleanup() {
    if [ -n "$server_pid" ]; then
        kill "$server_pid" 2>/dev/null || true
        wait "$server_pid" 2>/dev/null || true
    fi
    rm -rf "$work"
}
trap cleanup EXIT

verify_sources=$(find test/dev/mbanucu/phonerouter/core/sql test/dev/mbanucu/phonerouter/core/handover \
  -name 'SqliteCliDatabase.java' -o -name 'HandoverVerify.java' | sort)

load_core_classes "$work"
# shellcheck disable=SC2086
compile_verify_sources "$work" $verify_sources

java -cp "$classpath" dev.mbanucu.phonerouter.core.handover.HandoverVerify \
  > "$work/server.out" 2> "$work/server.err" &
server_pid=$!

waited=0
while ! grep -q '^READY ' "$work/server.out" 2>/dev/null; do
    waited=$((waited + 1))
    if [ "$waited" -gt 100 ] || ! kill -0 "$server_pid" 2>/dev/null; then
        cat "$work/server.out" "$work/server.err" >&2
        echo "fixture server did not start" >&2
        exit 1
    fi
    sleep 0.1
done

port=$(awk '/^READY / {print $2}' "$work/server.out")
token=$(awk '/^READY / {print $3}' "$work/server.out")

python3 scripts/verify-handover.py \
    --url "ws://127.0.0.1:$port/_events" \
    --base-url "http://127.0.0.1:$port" \
    --token "$token"
