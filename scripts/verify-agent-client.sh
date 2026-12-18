#!/bin/sh
# Verifies the Go agent against the real Java /_agent fixture: admission/lease,
# fake cloudflared tunnel spawn, local upstream probe, register endpoint visible
# via /_resolve, process-tree kill on shutdown, then fail-closed 1008 for an
# unknown gadget token with no retry loop and no token in output.
set -eu

here=$(cd "$(dirname "$0")/.." && pwd)
cd "$here"

work=$(mktemp -d "${TMPDIR:-/tmp}/phone-router-agent-client.XXXXXX")
server_pid=
agent_pid=
upstream_pid=
cleanup() {
    if [ -n "$agent_pid" ]; then
        kill "$agent_pid" 2>/dev/null || true
        wait "$agent_pid" 2>/dev/null || true
    fi
    if [ -n "$upstream_pid" ]; then
        kill "$upstream_pid" 2>/dev/null || true
        wait "$upstream_pid" 2>/dev/null || true
    fi
    if [ -n "$server_pid" ]; then
        kill "$server_pid" 2>/dev/null || true
        wait "$server_pid" 2>/dev/null || true
    fi
    rm -rf "$work"
}
trap cleanup EXIT

process_alive() {
    pid=$1
    [ -n "$pid" ] || return 1
    [ -r "/proc/$pid/stat" ] || return 1
    state=$(awk '{print $3}' "/proc/$pid/stat" 2>/dev/null || true)
    case "$state" in
        ""|Z|X) return 1 ;;
    esac
    return 0
}

wait_process_gone() {
    pid=$1
    waited=0
    while process_alive "$pid"; do
        waited=$((waited + 1))
        if [ "$waited" -gt 50 ]; then
            kill -9 "$pid" 2>/dev/null || true
            return 1
        fi
        sleep 0.1
    done
    return 0
}

mkdir -p "$work/classes" "$work/bin" "$work/upstream"
echo ok > "$work/upstream/index.html"
core_sources=$(find app/src/dev/mbanucu/phonerouter/core -name '*.java' -type f | sort)
verify_sources=$(find test/dev/mbanucu/phonerouter/core/sql test/dev/mbanucu/phonerouter/core/agent \
  -name 'SqliteCliDatabase.java' -o -name 'AgentClientVerify.java' | sort)

# shellcheck disable=SC2086
javac --release 17 -d "$work/classes" $core_sources $verify_sources
(cd agent && go build -o "$work/phone-router-agent" ./cmd/phone-router-agent)

cat > "$work/bin/cloudflared" <<'EOF'
#!/bin/sh
echo $$ > "$FAKE_TUNNEL_PID_FILE"
sleep 300 &
echo $! > "$FAKE_TUNNEL_CHILD_PID_FILE"
printf 'starting fake cloudflared\nhttps://verify-agent-tunnel.trycloudflare.com\n'
wait
EOF
chmod +x "$work/bin/cloudflared"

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

upstream_port=$(python3 - <<'PY'
import socket
sock = socket.socket()
sock.bind(("127.0.0.1", 0))
print(sock.getsockname()[1])
sock.close()
PY
)
python3 -m http.server "$upstream_port" --bind 127.0.0.1 --directory "$work/upstream" \
  > /dev/null 2>&1 &
upstream_pid=$!
waited=0
while ! curl -fsS "http://127.0.0.1:$upstream_port/" > /dev/null 2>&1; do
    waited=$((waited + 1))
    if [ "$waited" -gt 50 ]; then
        echo "local upstream server did not start" >&2
        exit 1
    fi
    sleep 0.1
done

cat > "$work/agent.json" <<EOF
{"directoryUrl":"http://127.0.0.1:$port","gadgetId":"laptop-agent","services":[{"name":"herdr","localPort":$upstream_port,"provider":"cloudflare-quick"}]}
EOF

PATH="$work/bin:$PATH" \
FAKE_TUNNEL_PID_FILE="$work/tunnel.pid" \
FAKE_TUNNEL_CHILD_PID_FILE="$work/tunnel-child.pid" \
PHONE_ROUTER_AGENT_TOKEN="$token" "$work/phone-router-agent" --config "$work/agent.json" \
  > "$work/agent.out" 2> "$work/agent.err" &
agent_pid=$!

waited=0
resolved=
while :; do
    resolved=$(curl -fsS -H "Authorization: Bearer $token" \
        "http://127.0.0.1:$port/_resolve/herdr" 2>/dev/null || true)
    case "$resolved" in
        *'"endpoint":"https://verify-agent-tunnel.trycloudflare.com"'*) break ;;
    esac
    waited=$((waited + 1))
    if ! kill -0 "$agent_pid" 2>/dev/null; then
        cat "$work/agent.out" "$work/agent.err" >&2
        echo "agent exited before registering its tunnel endpoint" >&2
        exit 1
    fi
    if [ "$waited" -gt 100 ]; then
        cat "$work/agent.out" "$work/agent.err" >&2
        echo "resolve did not return the agent's endpoint before timeout" >&2
        exit 1
    fi
    sleep 0.1
done
echo "$resolved"
if ! grep -q '^admitted service=herdr generation=1 ' "$work/agent.out"; then
    cat "$work/agent.out" "$work/agent.err" >&2
    echo "agent did not log admission" >&2
    exit 1
fi
if ! grep -q '^registered service=herdr endpoint=https://verify-agent-tunnel.trycloudflare.com$' "$work/agent.out"; then
    cat "$work/agent.out" "$work/agent.err" >&2
    echo "agent did not log endpoint registration" >&2
    exit 1
fi

waited=0
while [ ! -s "$work/tunnel-child.pid" ]; do
    waited=$((waited + 1))
    if [ "$waited" -gt 50 ]; then
        echo "fake tunnel did not record its child pid" >&2
        exit 1
    fi
    sleep 0.1
done
tunnel_pid=$(cat "$work/tunnel.pid")
tunnel_child=$(cat "$work/tunnel-child.pid")
if ! process_alive "$tunnel_pid" || ! process_alive "$tunnel_child"; then
    echo "fake tunnel process tree is not running" >&2
    exit 1
fi

kill "$agent_pid" 2>/dev/null || true
wait "$agent_pid" 2>/dev/null || true
agent_pid=
wait_process_gone "$tunnel_pid" || {
    echo "shutdown did not kill the tunnel process" >&2
    exit 1
}
wait_process_gone "$tunnel_child" || {
    echo "shutdown did not kill the tunnel child process" >&2
    exit 1
}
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
