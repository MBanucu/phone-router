#!/bin/sh
# Verifies the phone->owner command channel: a fake agent receives a command,
# ACKs it so the endpoint stays, and a command with no ACK escalates.
set -eu

here=$(cd "$(dirname "$0")/.." && pwd)
cd "$here"

. scripts/verify-java.sh

work=$(mktemp -d "${TMPDIR:-/tmp}/phone-router-command.XXXXXX")
server_pid=
cleanup() {
    if [ -n "$server_pid" ]; then
        kill "$server_pid" 2>/dev/null || true
        wait "$server_pid" 2>/dev/null || true
    fi
    rm -rf "$work"
}
trap cleanup EXIT

verify_sources=$(find test/dev/mbanucu/phonerouter/core/sql test/dev/mbanucu/phonerouter/core/agent \
  -name 'SqliteCliDatabase.java' -o -name 'CommandChannelVerify.java' | sort)

load_core_classes "$work"
# shellcheck disable=SC2086
compile_verify_sources "$work" $verify_sources

java -cp "$classpath" dev.mbanucu.phonerouter.core.agent.CommandChannelVerify \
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

python3 scripts/verify-command-channel.py \
    --url "ws://127.0.0.1:$port/_agent" \
    --base-url "http://127.0.0.1:$port" \
    --token "$token"
