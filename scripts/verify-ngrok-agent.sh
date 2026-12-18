#!/bin/sh
# Verifies the external ngrok agent script: config validation, dry-run output,
# run-mode argument construction, and that dry-run never executes ngrok.
# No real ngrok process is started and the live dev domain is not touched.
set -eu

here=$(cd "$(dirname "$0")/.." && pwd)
cd "$here"

agent=scripts/ngrok-agent.sh
[ -f "$agent" ] || {
    echo "FAIL: missing $agent" >&2
    exit 1
}

work=$(mktemp -d "${TMPDIR:-/tmp}/phone-router-ngrok-agent.XXXXXX")
trap 'rm -rf "$work"' EXIT

fake_bin=$work/bin
mkdir -p "$fake_bin"
call_log=$work/ngrok.calls
cat > "$fake_bin/ngrok" <<EOF
#!/bin/sh
printf '%s\n' "\$*" >> "$call_log"
exit 0
EOF
chmod +x "$fake_bin/ngrok"

fail() {
    echo "FAIL: $*" >&2
    if [ -f "$work/out" ]; then
        echo "--- stdout ---" >&2
        cat "$work/out" >&2
    fi
    if [ -f "$work/err" ]; then
        echo "--- stderr ---" >&2
        cat "$work/err" >&2
    fi
    exit 1
}

expect_ok() {
    name=$1
    shift
    PATH="$fake_bin:$PATH" "$@" > "$work/out" 2> "$work/err" || fail "$name failed"
}

expect_fail() {
    name=$1
    shift
    if PATH="$fake_bin:$PATH" "$@" > "$work/out" 2> "$work/err"; then
        fail "$name unexpectedly succeeded"
    fi
}

write_config() {
    printf '%s\n' "$2" > "$1"
}

valid_config=$work/valid.conf
write_config "$valid_config" "BASE_URL=https://router-test.ngrok-free.app
DIRECTORY_PORT=8787"

expect_ok "dry-run" "$agent" --dry-run --config "$valid_config"
[ ! -s "$call_log" ] || fail "dry-run executed ngrok"
grep -qx 'command: ngrok http --url=https://router-test.ngrok-free.app --log=stdout http://127.0.0.1:8787' "$work/out" \
    || fail "dry-run printed the wrong command"

expect_ok "check" "$agent" --check --config "$valid_config"
[ ! -s "$call_log" ] || fail "check executed ngrok"
grep -q 'config: OK' "$work/out" || fail "check did not confirm config"

default_port_config=$work/default-port.conf
write_config "$default_port_config" "BASE_URL=https://router-test.ngrok-free.app"
expect_ok "default-port" "$agent" --dry-run --config "$default_port_config"
grep -q 'http://127.0.0.1:8787' "$work/out" || fail "default directory port is not 8787"

custom_port_config=$work/custom-port.conf
write_config "$custom_port_config" "BASE_URL=https://router-test.ngrok-free.app/
DIRECTORY_PORT=9090"
expect_ok "custom-port" "$agent" --dry-run --config "$custom_port_config"
grep -qx 'command: ngrok http --url=https://router-test.ngrok-free.app --log=stdout http://127.0.0.1:9090' "$work/out" \
    || fail "trailing slash normalization or custom port failed"

PATH="$fake_bin:$PATH" PHONE_ROUTER_BASE_URL=https://env-test.ngrok-free.app \
    PHONE_ROUTER_DIRECTORY_PORT=8788 \
    "$agent" --dry-run --config "$valid_config" > "$work/out" 2> "$work/err" \
    || fail "env override failed"
grep -qx 'command: ngrok http --url=https://env-test.ngrok-free.app --log=stdout http://127.0.0.1:8788' "$work/out" \
    || fail "environment did not override config values"

bad_url_config=$work/bad-url.conf
for bad_url in \
    "http://router-test.ngrok-free.app" \
    "router-test.ngrok-free.app" \
    "https://router-test.ngrok-free.app/api" \
    "https://router-test.ngrok-free.app?x=1" \
    "https://user@router-test.ngrok-free.app" \
    "https://localhost" \
    "https://router_test.ngrok-free.app"; do
    write_config "$bad_url_config" "BASE_URL=$bad_url"
    expect_fail "invalid base URL $bad_url" "$agent" --check --config "$bad_url_config"
done

bad_port_config=$work/bad-port.conf
for bad_port in 0 65536 abc ""; do
    write_config "$bad_port_config" "BASE_URL=https://router-test.ngrok-free.app
DIRECTORY_PORT=$bad_port"
    expect_fail "invalid directory port $bad_port" \
        "$agent" --check --config "$bad_port_config"
done

bad_key_config=$work/bad-key.conf
write_config "$bad_key_config" "BASE_URL=https://router-test.ngrok-free.app
TYPO=1"
expect_fail "unknown config key" "$agent" --check --config "$bad_key_config"

malformed_config=$work/malformed.conf
write_config "$malformed_config" "not-a-setting"
expect_fail "malformed config line" "$agent" --check --config "$malformed_config"

expect_fail "missing config file" "$agent" --check --config "$work/missing.conf"

no_ngrok_path=$work/no-ngrok-bin
mkdir -p "$no_ngrok_path"
if PATH="$no_ngrok_path" "$agent" --dry-run --config "$valid_config" \
    > "$work/out" 2> "$work/err"; then
    fail "missing ngrok binary unexpectedly succeeded"
fi
grep -q 'ngrok binary missing' "$work/err" || fail "missing binary error is unclear"

if "$agent" --config "$valid_config" > "$work/out" 2> "$work/err"; then
    fail "missing mode unexpectedly succeeded"
fi
grep -q 'usage:' "$work/err" || fail "missing mode did not print usage"

: > "$call_log"
expect_ok "run" "$agent" run --config "$valid_config"
[ "$(cat "$call_log")" = "http --url=https://router-test.ngrok-free.app --log=stdout http://127.0.0.1:8787" ] \
    || fail "run did not exec ngrok with the expected args"

echo "PASS verify-ngrok-agent"
