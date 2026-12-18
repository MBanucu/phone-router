#!/bin/sh
# Verifies the LAN shortcut forwarder: a client reaches a loopback dummy
# service through the hotspot address while the hotspot is up, and the
# listener is gone after the hotspot turns off.
set -eu

here=$(cd "$(dirname "$0")/.." && pwd)
cd "$here"

work=$(mktemp -d "${TMPDIR:-/tmp}/phone-router-lan-forwarder.XXXXXX")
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
verify_source=test/dev/mbanucu/phonerouter/core/shortcut/LanForwarderVerify.java

# shellcheck disable=SC2086
javac --release 17 -d "$work/classes" $core_sources "$verify_source"

java -cp "$work/classes" dev.mbanucu.phonerouter.core.shortcut.LanForwarderVerify \
  > "$work/server.out" 2> "$work/server.err" &
server_pid=$!

waited=0
while ! grep -q '^READY ' "$work/server.out" 2>/dev/null; do
    waited=$((waited + 1))
    if [ "$waited" -gt 100 ] || ! kill -0 "$server_pid" 2>/dev/null; then
        cat "$work/server.out" "$work/server.err" >&2
        echo "forwarder fixture did not start" >&2
        exit 1
    fi
    sleep 0.1
done

control_port=$(awk '/^READY / {print $2}' "$work/server.out")
bind_host=$(awk '/^READY / {print $3}' "$work/server.out")
service_port=$(awk '/^READY / {print $4}' "$work/server.out")

echo "forwarder bound on $bind_host:$service_port -> 127.0.0.1:$service_port"
response=$(curl --noproxy '*' -fsS --max-time 3 "http://$bind_host:$service_port/")
echo "hotspot client response: $(printf '%s' "$response" | tr -d '\n')"
case "$response" in
    *"phone-router dummy service ok"*) ;;
    *)
        echo "unexpected response through forwarder: $response" >&2
        exit 1
        ;;
esac

echo "hotspot off:"
curl -fsS --max-time 3 -X POST "http://127.0.0.1:$control_port/hotspot-off"
status=$(curl -fsS --max-time 3 "http://127.0.0.1:$control_port/status")
echo "$status" | grep -q '^forwarding=0$'
echo "$status" | grep -q 'lan forwarder stopped dummy'

set +e
curl --noproxy '*' -fsS --max-time 2 "http://$bind_host:$service_port/" \
  > "$work/after.out" 2> "$work/after.err"
curl_code=$?
set -e
if [ "$curl_code" -eq 0 ]; then
    echo "forwarder still answered after hotspot off" >&2
    exit 1
fi
echo "after hotspot off: connection failed (curl exit $curl_code): $(tr '\n' ' ' < "$work/after.err")"

echo "hotspot on again:"
curl -fsS --max-time 3 -X POST "http://127.0.0.1:$control_port/hotspot-on" > /dev/null
recovered=$(curl --noproxy '*' -fsS --max-time 3 "http://$bind_host:$service_port/")
case "$recovered" in
    *"phone-router dummy service ok"*) ;;
    *)
        echo "unexpected response after hotspot back on: $recovered" >&2
        exit 1
        ;;
esac
echo "after hotspot on again: $(printf '%s' "$recovered" | tr -d '\n')"
echo "PASS verify-lan-forwarder"
