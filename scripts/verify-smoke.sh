#!/bin/sh
# Verifies the Epic 7 smoke path end to end on loopback: a Go agent with a
# fake tunnel registers the dummy service against the Java directory fixture,
# resolve and redirect work, a forced rotation flips the generation, the Go
# subscriber daemon ACKs, and the old endpoint retires to the loopback dummy
# HTTP service. No ngrok or public endpoint is started or moved.
set -eu

here=$(cd "$(dirname "$0")/.." && pwd)
cd "$here"

work=$(mktemp -d "${TMPDIR:-/tmp}/phone-router-smoke.XXXXXX")
server_pid=
dummy_pid=
cleanup() {
    if [ -n "$dummy_pid" ]; then
        kill "$dummy_pid" 2>/dev/null || true
        wait "$dummy_pid" 2>/dev/null || true
    fi
    if [ -n "$server_pid" ]; then
        kill "$server_pid" 2>/dev/null || true
        wait "$server_pid" 2>/dev/null || true
    fi
    rm -rf "$work"
}
trap cleanup EXIT

mkdir -p "$work/classes" "$work/bin" "$work/dummy"
printf 'smoke-dummy-ok\n' > "$work/dummy/index.html"

core_sources=$(find app/src/dev/mbanucu/phonerouter/core -name '*.java' -type f | sort)
verify_sources=$(find test/dev/mbanucu/phonerouter/core \
  -maxdepth 2 \( -name 'SqliteCliDatabase.java' -o -name 'SmokeVerify.java' \) | sort)

# shellcheck disable=SC2086
javac --release 17 -d "$work/classes" $core_sources $verify_sources
(cd agent && go build -o "$work/phone-router-agent" ./cmd/phone-router-agent)

cat > "$work/bin/cloudflared" <<'EOF'
#!/bin/sh
echo $$ > "$FAKE_TUNNEL_PID_FILE"
sleep 300 &
echo $! > "$FAKE_TUNNEL_CHILD_PID_FILE"
printf 'starting fake cloudflared\nhttps://smoke-tunnel.trycloudflare.com\n'
wait
EOF
chmod +x "$work/bin/cloudflared"

dummy_port=$(python3 - <<'PY'
import socket
sock = socket.socket()
sock.bind(("127.0.0.1", 0))
print(sock.getsockname()[1])
sock.close()
PY
)
python3 -m http.server "$dummy_port" --bind 127.0.0.1 --directory "$work/dummy" \
    > "$work/dummy.out" 2> "$work/dummy.err" &
dummy_pid=$!
waited=0
while ! curl -fsS "http://127.0.0.1:$dummy_port/" > /dev/null 2>&1; do
    waited=$((waited + 1))
    if [ "$waited" -gt 50 ]; then
        cat "$work/dummy.out" "$work/dummy.err" >&2
        echo "FAIL verify-smoke: dummy HTTP service did not start" >&2
        exit 1
    fi
    sleep 0.1
done

java -cp "$work/classes" dev.mbanucu.phonerouter.core.SmokeVerify \
    > "$work/server.out" 2> "$work/server.err" &
server_pid=$!
waited=0
while ! grep -q '^READY ' "$work/server.out" 2>/dev/null; do
    waited=$((waited + 1))
    if [ "$waited" -gt 100 ] || ! kill -0 "$server_pid" 2>/dev/null; then
        cat "$work/server.out" "$work/server.err" >&2
        echo "FAIL verify-smoke: directory fixture did not start" >&2
        exit 1
    fi
    sleep 0.1
done
port=$(awk '/^READY / {print $2}' "$work/server.out")
token=$(awk '/^READY / {print $3}' "$work/server.out")

python3 scripts/verify-smoke.py \
    --base-url "http://127.0.0.1:$port" \
    --token "$token" \
    --agent-binary "$work/phone-router-agent" \
    --fake-bin "$work/bin" \
    --work-dir "$work" \
    --dummy-port "$dummy_port" \
    --dummy-url "http://127.0.0.1:$dummy_port"
