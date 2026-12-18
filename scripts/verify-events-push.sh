#!/bin/sh
# Verifies /_events pushes endpoint.changed on flip: a script subscribes,
# triggers a flip, and receives the pushed event over the WebSocket.
set -eu

here=$(cd "$(dirname "$0")/.." && pwd)
cd "$here"

work=$(mktemp -d "${TMPDIR:-/tmp}/phone-router-events-push.XXXXXX")
server_pid=
cleanup() {
    if [ -n "$server_pid" ]; then
        kill "$server_pid" 2>/dev/null || true
        wait "$server_pid" 2>/dev/null || true
    fi
    rm -rf "$work"
}
trap cleanup EXIT

mkdir -p "$work/classes"

core_sources=$(find app/src/dev/mbanucu/phonerouter/core -name '*.java' -type f | sort)
verify_sources=$(find test/dev/mbanucu/phonerouter/core/sql test/dev/mbanucu/phonerouter/core/events \
  -name 'SqliteCliDatabase.java' -o -name 'EventsPushVerify.java' | sort)

# shellcheck disable=SC2086
javac --release 17 -d "$work/classes" $core_sources $verify_sources

java -cp "$work/classes" dev.mbanucu.phonerouter.core.events.EventsPushVerify \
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

python3 scripts/verify-events-push.py \
    --url "ws://127.0.0.1:$port/_events" \
    --token "$token" \
    --service herdr \
    --flip-url "http://127.0.0.1:$port/_verify/flip" \
    --expected-endpoint "https://herdr-rotated.example"
