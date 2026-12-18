#!/bin/sh
# Verifies the LAN directory door: curl reaches the directory on the hotspot
# address while the hotspot is up, auth rules stay unchanged, a public address
# is refused, and the port closes when the hotspot turns off.
set -eu

here=$(cd "$(dirname "$0")/.." && pwd)
cd "$here"

work=$(mktemp -d "${TMPDIR:-/tmp}/phone-router-lan-directory.XXXXXX")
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
verify_sources="test/dev/mbanucu/phonerouter/core/sql/SqliteCliDatabase.java
test/dev/mbanucu/phonerouter/core/shortcut/LanDirectoryVerify.java"

# shellcheck disable=SC2086
javac --release 17 -d "$work/classes" $core_sources $verify_sources

java -cp "$work/classes" dev.mbanucu.phonerouter.core.shortcut.LanDirectoryVerify \
  > "$work/server.out" 2> "$work/server.err" &
server_pid=$!

waited=0
while ! grep -q '^READY ' "$work/server.out" 2>/dev/null; do
    waited=$((waited + 1))
    if [ "$waited" -gt 100 ] || ! kill -0 "$server_pid" 2>/dev/null; then
        cat "$work/server.out" "$work/server.err" >&2
        echo "directory fixture did not start" >&2
        exit 1
    fi
    sleep 0.1
done

control_port=$(awk '/^READY / {print $2}' "$work/server.out")
bind_host=$(awk '/^READY / {print $3}' "$work/server.out")
directory_port=$(awk '/^READY / {print $4}' "$work/server.out")

echo "directory bound on $bind_host:$directory_port"
health=$(curl --noproxy '*' -fsS --max-time 3 "http://$bind_host:$directory_port/_health")
echo "hotspot curl /_health: $(printf '%s' "$health" | tr -d '\n')"
case "$health" in
    *'"ok":true'*) ;;
    *)
        echo "unexpected health response through LAN directory: $health" >&2
        exit 1
        ;;
esac

admin_code=$(curl --noproxy '*' -sS --max-time 3 -o /dev/null -w '%{http_code}' \
    "http://$bind_host:$directory_port/_admin/routes")
echo "hotspot curl /_admin/routes without token: HTTP $admin_code"
if [ "$admin_code" != "401" ]; then
    echo "unauthenticated admin request must be rejected with 401" >&2
    exit 1
fi

hidden_code=$(curl --noproxy '*' -sS --max-time 3 -o /dev/null -w '%{http_code}' \
    "http://$bind_host:$directory_port/secret")
echo "hotspot curl /secret unauthenticated: HTTP $hidden_code"
if [ "$hidden_code" != "404" ]; then
    echo "unauthenticated unknown path must return 404" >&2
    exit 1
fi

status=$(curl -fsS --max-time 3 "http://127.0.0.1:$control_port/status")
echo "$status" | grep -q '^bindings=1$'
echo "$status" | grep -q "refused bind address 203.0.113.10 on wlan0"
echo "$status" | grep -q "lan directory started on $bind_host:$directory_port"

echo "hotspot off:"
curl -fsS --max-time 3 -X POST "http://127.0.0.1:$control_port/hotspot-off" > /dev/null
status=$(curl -fsS --max-time 3 "http://127.0.0.1:$control_port/status")
echo "$status" | grep -q '^bindings=0$'
echo "$status" | grep -q "lan directory stopped on $bind_host:$directory_port"

set +e
curl --noproxy '*' -fsS --max-time 2 "http://$bind_host:$directory_port/_health" \
  > "$work/after.out" 2> "$work/after.err"
curl_code=$?
set -e
if [ "$curl_code" -eq 0 ]; then
    echo "directory still answered after hotspot off" >&2
    exit 1
fi
echo "after hotspot off: connection failed (curl exit $curl_code): $(tr '\n' ' ' < "$work/after.err")"

echo "hotspot on again:"
curl -fsS --max-time 3 -X POST "http://127.0.0.1:$control_port/hotspot-on" > /dev/null
recovered=$(curl --noproxy '*' -fsS --max-time 3 "http://$bind_host:$directory_port/_health")
echo "after hotspot on again: $(printf '%s' "$recovered" | tr -d '\n')"
case "$recovered" in
    *'"ok":true'*) ;;
    *)
        echo "unexpected response after hotspot back on: $recovered" >&2
        exit 1
        ;;
esac
echo "PASS verify-lan-directory"
