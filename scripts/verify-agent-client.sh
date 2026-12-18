#!/bin/sh
# Verifies the Go agent WSS client against the real Java /_agent fixture:
# admission/lease for the configured service, then fail-closed stop on 1008
# for an unknown gadget token with no retry loop and no token in output.
set -eu

here=$(cd "$(dirname "$0")/.." && pwd)
cd "$here"

work=$(mktemp -d "${TMPDIR:-/tmp}/phone-router-agent-client.XXXXXX")
server_pid=
agent_pid=
cleanup() {
    if [ -n "$agent_pid" ]; then
        kill "$agent_pid" 2>/dev/null || true
        wait "$agent_pid" 2>/dev/null || true
    fi
    if [ -n "$server_pid" ]; then
        kill "$server_pid" 2>/dev/null || true
        wait "$server_pid" 2>/dev/null || true
    fi
    rm -rf "$work"
}
trap cleanup EXIT

mkdir -p "$work/classes"
core_sources=$(find app/src/dev/mbanucu/phonerouter/core -name '*.java' -type f | sort)
verify_sources=$(find test/dev/mbanucu/phonerouter/core/sql test/dev/mbanucu/phonerouter/core/agent \
  -name 'SqliteCliDatabase.java' -o -name 'AgentClientVerify.java' | sort)

# shellcheck disable=SC2086
javac --release 17 -d "$work/classes" $core_sources $verify_sources
(cd agent && go build -o "$work/phone-router-agent" ./cmd/phone-router-agent)

java -cp "$work/classes" dev.mbanucu.phonerouter.core.agent.AgentClientVerify \
  > "$work/server.out" 2> "$work/server.err" &
server_pid=$!

waited=0
while ! grep -q '^READY ' "$work/server.out" 2>/dev/null; do
    waited=$((waited + 1))
    if [ "$waited" -gt 100 ] || ! kill -0 "$server_pid" 2>/dev/null; then
        cat "$work/server.out" "$work/server.err" >&2
        echo "agent fixture server did not start" >&2
        exit 1
    fi
    sleep 0.1
done
port=$(awk '/^READY / {print $2}' "$work/server.out")
token=$(awk '/^READY / {print $3}' "$work/server.out")

cat > "$work/agent.json" <<EOF
{"directoryUrl":"http://127.0.0.1:$port","gadgetId":"laptop-agent","services":[{"name":"herdr","localPort":7681,"provider":"cloudflare-quick"}]}
EOF

PHONE_ROUTER_AGENT_TOKEN="$token" "$work/phone-router-agent" --config "$work/agent.json" \
  > "$work/agent.out" 2> "$work/agent.err" &
agent_pid=$!
waited=0
while ! grep -q '^admitted service=herdr generation=1 ' "$work/agent.out" 2>/dev/null; do
    waited=$((waited + 1))
    if ! kill -0 "$agent_pid" 2>/dev/null; then
        cat "$work/agent.out" "$work/agent.err" >&2
        echo "agent exited before admission" >&2
        exit 1
    fi
    if [ "$waited" -gt 100 ]; then
        cat "$work/agent.out" "$work/agent.err" >&2
        echo "agent did not admit before timeout" >&2
        exit 1
    fi
    sleep 0.1
done
kill "$agent_pid" 2>/dev/null || true
wait "$agent_pid" 2>/dev/null || true
agent_pid=
if grep -Fq -- "$token" "$work/agent.out" "$work/agent.err"; then
    echo "agent output leaked the bearer token" >&2
    exit 1
fi
cat "$work/agent.out"

bad_status=0
timeout 5 env PHONE_ROUTER_AGENT_TOKEN="wrong-gadget-token" \
    "$work/phone-router-agent" --config "$work/agent.json" \
    > "$work/bad.out" 2> "$work/bad.err" || bad_status=$?
if [ "$bad_status" -eq 124 ]; then
    echo "agent retried after 1008 policy close" >&2
    cat "$work/bad.out" "$work/bad.err" >&2
    exit 1
fi
if [ "$bad_status" -ne 1 ]; then
    echo "unknown gadget exit code $bad_status, want 1" >&2
    cat "$work/bad.out" "$work/bad.err" >&2
    exit 1
fi
if ! grep -q '1008' "$work/bad.err"; then
    cat "$work/bad.out" "$work/bad.err" >&2
    echo "missing 1008 failure" >&2
    exit 1
fi
if grep -Fq -- "wrong-gadget-token" "$work/bad.out" "$work/bad.err"; then
    echo "agent output leaked the bearer token" >&2
    exit 1
fi
cat "$work/bad.err"
echo "PASS verify-agent-client"
