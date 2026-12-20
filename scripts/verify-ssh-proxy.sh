#!/bin/sh
# Verifies phone-router-agent ssh-proxy end to end: builds the CLI, serves a
# fake directory, and ssh's to a dummy sshd through config/ssh_config.example
# (pinned host key, StrictHostKeyChecking yes) when sshd/ssh can start it;
# otherwise pipes bytes through the proxy to a fake TCP echo service. Also
# checks fail-closed exit 4 for a tunnel-only candidate and no token leakage.
set -eu

here=$(cd "$(dirname "$0")/.." && pwd)
cd "$here"

work=$(mktemp -d "${TMPDIR:-/tmp}/phone-router-ssh-proxy.XXXXXX")
directory_pid=
target_pid=
cleanup() {
    if [ -n "$target_pid" ]; then
        kill "$target_pid" 2>/dev/null || true
        wait "$target_pid" 2>/dev/null || true
    fi
    if [ -n "$directory_pid" ]; then
        kill "$directory_pid" 2>/dev/null || true
        wait "$directory_pid" 2>/dev/null || true
    fi
    rm -rf "$work"
}
trap cleanup EXIT

token="verify-ssh-proxy-token"
printf '%s\n' "$token" > "$work/agent.token"
chmod 600 "$work/agent.token"

(cd agent && go build -o "$work/phone-router-agent" ./cmd/phone-router-agent)

wait_for_file() {
    path=$1
    waited=0
    while [ ! -s "$path" ]; do
        waited=$((waited + 1))
        if [ "$waited" -gt 100 ]; then
            echo "timed out waiting for $path" >&2
            exit 1
        fi
        sleep 0.1
    done
}

wait_for_port() {
    port=$1
    waited=0
    while ! python3 - "$port" <<'PY'
import socket, sys
sock = socket.socket()
try:
    sys.exit(0 if sock.connect_ex(("127.0.0.1", int(sys.argv[1]))) == 0 else 1)
finally:
    sock.close()
PY
    do
        waited=$((waited + 1))
        if [ "$waited" -gt 50 ]; then
            return 1
        fi
        sleep 0.1
    done
}

mode=echo
if command -v sshd >/dev/null 2>&1 &&
    command -v ssh >/dev/null 2>&1 &&
    command -v ssh-keygen >/dev/null 2>&1; then
    mkdir -p "$work/sshd"
    ssh-keygen -q -t ed25519 -N '' -f "$work/sshd/host_key"
    ssh-keygen -q -t ed25519 -N '' -f "$work/sshd/client_key"
    cp "$work/sshd/client_key.pub" "$work/sshd/authorized_keys"
    chmod 600 "$work/sshd/authorized_keys"
    target_port=$(python3 - <<'PY'
import socket
sock = socket.socket()
sock.bind(("127.0.0.1", 0))
print(sock.getsockname()[1])
sock.close()
PY
)
    cat > "$work/sshd/sshd_config" <<EOF
Port $target_port
ListenAddress 127.0.0.1
HostKey $work/sshd/host_key
PidFile $work/sshd/sshd.pid
AuthorizedKeysFile $work/sshd/authorized_keys
PubkeyAuthentication yes
PasswordAuthentication no
KbdInteractiveAuthentication no
PermitEmptyPasswords no
StrictModes no
LogLevel ERROR
AllowTcpForwarding no
EOF
    sshd -D -e -f "$work/sshd/sshd_config" > "$work/sshd/sshd.log" 2>&1 &
    target_pid=$!
    if wait_for_port "$target_port"; then
        mode=sshd
    else
        echo "dummy sshd did not start; falling back to TCP echo:" >&2
        cat "$work/sshd/sshd.log" >&2 || true
        kill "$target_pid" 2>/dev/null || true
        wait "$target_pid" 2>/dev/null || true
        target_pid=
    fi
fi

if [ "$mode" = "sshd" ]; then
    printf 'phone-router-ssh %s\n' "$(cat "$work/sshd/host_key.pub")" > "$work/sshd/known_hosts"
    chmod 600 "$work/sshd/known_hosts"
    sed \
        -e "s|HostName ssh.phone-router.invalid|HostName 127.0.0.1|" \
        -e "s|User your-user|User $(id -un)|" \
        -e "s|Port 22|Port $target_port|" \
        -e "s|ProxyCommand phone-router-agent --config %d/.config/phone-router/agent.json ssh-proxy ssh|ProxyCommand $work/phone-router-agent --config $work/agent.json ssh-proxy ssh|" \
        -e "s|UserKnownHostsFile ~/.ssh/phone_router_known_hosts|UserKnownHostsFile $work/sshd/known_hosts|" \
        -e "s|IdentityFile ~/.ssh/phone_router_ed25519|IdentityFile $work/sshd/client_key|" \
        config/ssh_config.example > "$work/sshd/ssh_config"
else
    python3 - "$work/echo.port" <<'PY' > "$work/echo.log" 2>&1 &
import socket, sys, threading
sock = socket.socket()
sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
sock.bind(("127.0.0.1", 0))
sock.listen()
with open(sys.argv[1], "w") as handle:
    handle.write(str(sock.getsockname()[1]))

def handle(connection):
    try:
        while True:
            data = connection.recv(4096)
            if not data:
                return
            connection.sendall(data)
    finally:
        connection.close()

while True:
    connection, _ = sock.accept()
    threading.Thread(target=handle, args=(connection,), daemon=True).start()
PY
    target_pid=$!
    wait_for_file "$work/echo.port"
    target_port=$(cat "$work/echo.port")
fi

printf 'tcp\n' > "$work/mode"
python3 - "$work/directory.port" "$work/mode" "$target_port" "$token" <<'PY' > "$work/directory.log" 2>&1 &
import http.server, json, sys, time

port_file, mode_file, target_port, token = sys.argv[1:5]

class ResolveHandler(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        if self.path not in ("/_resolve/ssh", "/_resolve/ssh.dir"):
            self.send_error(404)
            return
        if self.headers.get("Authorization") != "Bearer " + token:
            self.send_error(401)
            return
        with open(mode_file) as handle:
            mode = handle.read().strip()
        now = int(time.time() * 1000)
        expires = now - 1000 if mode == "expired" else now + 300000
        lookup_expires = expires if mode == "expired" else expires + 600000
        service = "ssh"
        endpoint = "https://192.0.2.1:443"
        if mode == "tcp":
            candidates = [{
                "kind": "hotspot",
                "address": "127.0.0.1:" + target_port,
                "ttl": 300000,
                "expiresAt": expires,
            }]
        else:
            candidates = [{
                "kind": "tunnel",
                "address": "https://192.0.2.1:443",
                "ttl": 300000,
                "expiresAt": expires,
            }]
        if self.path == "/_resolve/ssh.dir":
            service = "ssh.dir"
            endpoint = "tcp://127.0.0.1:" + target_port
            candidates = [{
                "kind": "tunnel",
                "address": "https://192.0.2.1:443",
                "ttl": 300000,
                "expiresAt": expires,
            }]
        body = json.dumps({
            "service": service,
            "provider": "pinggy",
            "endpoint": endpoint,
            "generation": 7,
            "issuedAt": now,
            "expiresAt": lookup_expires,
            "health": "healthy",
            "candidates": candidates,
        }).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, *args):
        pass

server = http.server.HTTPServer(("127.0.0.1", 0), ResolveHandler)
with open(port_file, "w") as handle:
    handle.write(str(server.server_address[1]))
server.serve_forever()
PY
directory_pid=$!
wait_for_file "$work/directory.port"
directory_port=$(cat "$work/directory.port")

cat > "$work/agent.json" <<EOF
{"directoryUrl":"http://127.0.0.1:$directory_port","gadgetId":"laptop-ssh","tokenFile":"agent.token","services":[{"name":"ssh","localPort":22,"provider":"pinggy"}]}
EOF

if [ "$mode" = "sshd" ]; then
    ssh -F "$work/sshd/ssh_config" router-ssh 'printf SSH_OK' \
        > "$work/ssh.out" 2> "$work/ssh.err"
    if [ "$(cat "$work/ssh.out")" != "SSH_OK" ]; then
        echo "ssh through proxy did not return SSH_OK" >&2
        cat "$work/ssh.out" "$work/ssh.err" >&2
        exit 1
    fi
    if ! grep -q "ssh-proxy: service=ssh chosen hotspot 127.0.0.1:$target_port" "$work/ssh.err"; then
        echo "ssh stderr missing chosen hotspot candidate" >&2
        cat "$work/ssh.err" >&2
        exit 1
    fi
    if grep -Fq -- "$token" "$work/ssh.out" "$work/ssh.err"; then
        echo "ssh or proxy output leaked the bearer token" >&2
        exit 1
    fi
    cat "$work/ssh.out"
    echo
    cat "$work/ssh.err"

    ssh-keygen -q -t ed25519 -N '' -f "$work/sshd/wrong_host_key"
    printf 'phone-router-ssh %s\n' "$(cat "$work/sshd/wrong_host_key.pub")" \
        > "$work/sshd/wrong_known_hosts"
    chmod 600 "$work/sshd/wrong_known_hosts"
    wrong_status=0
    ssh -F "$work/sshd/ssh_config" \
        -o "UserKnownHostsFile=$work/sshd/wrong_known_hosts" \
        router-ssh 'printf SHOULD_NOT_RUN' \
        > "$work/wrong.out" 2> "$work/wrong.err" || wrong_status=$?
    if [ "$wrong_status" -eq 0 ]; then
        echo "ssh accepted a mismatched pinned host key" >&2
        exit 1
    fi
    if ! grep -q 'Host key verification failed' "$work/wrong.err"; then
        echo "mismatched host key did not fail closed with strict checking" >&2
        cat "$work/wrong.err" >&2
        exit 1
    fi
    echo "PASS verify-ssh-proxy (dummy sshd via ProxyCommand + pinned host key)"
else
    printf 'echo through ssh-proxy\n' | \
        "$work/phone-router-agent" --config "$work/agent.json" ssh-proxy ssh \
        > "$work/proxy.out" 2> "$work/proxy.err"
    if [ "$(cat "$work/proxy.out")" != "echo through ssh-proxy" ]; then
        echo "TCP echo through ssh-proxy did not round-trip" >&2
        cat "$work/proxy.out" "$work/proxy.err" >&2
        exit 1
    fi
    if ! grep -q "ssh-proxy: service=ssh chosen hotspot 127.0.0.1:$target_port" "$work/proxy.err"; then
        echo "proxy stderr missing chosen hotspot candidate" >&2
        cat "$work/proxy.err" >&2
        exit 1
    fi
    if grep -Fq -- "$token" "$work/proxy.out" "$work/proxy.err"; then
        echo "proxy output leaked the bearer token" >&2
        exit 1
    fi
    cat "$work/proxy.out"
    echo
    cat "$work/proxy.err"
    echo "PASS verify-ssh-proxy (TCP echo fallback; sshd/ssh unavailable)"
fi

printf 'tunnel\n' > "$work/mode"
closed_status=0
printf 'must not flow\n' | \
    "$work/phone-router-agent" --config "$work/agent.json" ssh-proxy ssh \
    > "$work/closed.out" 2> "$work/closed.err" || closed_status=$?
if [ "$closed_status" -ne 4 ]; then
    echo "tunnel-only ssh-proxy exit code $closed_status, want 4" >&2
    cat "$work/closed.out" "$work/closed.err" >&2
    exit 1
fi
if [ -s "$work/closed.out" ]; then
    echo "tunnel-only ssh-proxy wrote to stdout" >&2
    exit 1
fi
if ! grep -q 'no TCP candidate' "$work/closed.err"; then
    echo "tunnel-only ssh-proxy missing fail-closed error" >&2
    cat "$work/closed.err" >&2
    exit 1
fi
cat "$work/closed.err"
echo "PASS verify-ssh-proxy fail-closed"

printf 'tcp\n' > "$work/mode"
if [ "$mode" = "sshd" ]; then
    sed \
        -e "s|HostName ssh.dir|HostName 127.0.0.1|" \
        -e "s|User your-user|User $(id -un)|" \
        -e "s|Port 22|Port $target_port|" \
        -e "s|ProxyCommand phone-router-agent --config %d/.config/phone-router/agent.json ssh-proxy ssh.dir|ProxyCommand $work/phone-router-agent --config $work/agent.json ssh-proxy ssh.dir|" \
        -e "s|UserKnownHostsFile ~/.ssh/phone_router_known_hosts|UserKnownHostsFile $work/sshd/known_hosts|" \
        -e "s|IdentityFile ~/.ssh/phone_router_ed25519|IdentityFile $work/sshd/client_key|" \
        config/ssh_config.ssh-dir.example > "$work/sshd/ssh_config_ssh_dir"
    ssh -F "$work/sshd/ssh_config_ssh_dir" ssh-dir 'printf SSH_DIR_OK' \
        > "$work/endpoint.out" 2> "$work/endpoint.err"
    if [ "$(cat "$work/endpoint.out")" != "SSH_DIR_OK" ]; then
        echo "ssh through ssh.dir endpoint did not return SSH_DIR_OK" >&2
        cat "$work/endpoint.out" "$work/endpoint.err" >&2
        exit 1
    fi
else
    printf 'echo through ssh.dir endpoint\n' | \
        "$work/phone-router-agent" --config "$work/agent.json" ssh-proxy ssh.dir \
        > "$work/endpoint.out" 2> "$work/endpoint.err"
    if [ "$(cat "$work/endpoint.out")" != "echo through ssh.dir endpoint" ]; then
        echo "TCP echo through ssh.dir endpoint did not round-trip" >&2
        cat "$work/endpoint.out" "$work/endpoint.err" >&2
        exit 1
    fi
fi
if ! grep -q "ssh-proxy: service=ssh.dir chosen endpoint 127.0.0.1:$target_port" "$work/endpoint.err"; then
    echo "proxy stderr missing chosen endpoint lease" >&2
    cat "$work/endpoint.err" >&2
    exit 1
fi
if grep -Fq -- "$token" "$work/endpoint.out" "$work/endpoint.err"; then
    echo "ssh.dir proxy output leaked the bearer token" >&2
    exit 1
fi
cat "$work/endpoint.out"
echo
cat "$work/endpoint.err"
echo "PASS verify-ssh-proxy ssh.dir endpoint"

printf 'expired\n' > "$work/mode"
expired_status=0
printf 'must not flow\n' | \
    "$work/phone-router-agent" --config "$work/agent.json" ssh-proxy ssh.dir \
    > "$work/expired.out" 2> "$work/expired.err" || expired_status=$?
if [ "$expired_status" -ne 3 ]; then
    echo "expired ssh-proxy lookup exit code $expired_status, want 3" >&2
    cat "$work/expired.out" "$work/expired.err" >&2
    exit 1
fi
if [ -s "$work/expired.out" ]; then
    echo "expired ssh-proxy lookup wrote to stdout" >&2
    exit 1
fi
if ! grep -q 'expired' "$work/expired.err"; then
    echo "expired ssh-proxy lookup missing fail-closed error" >&2
    cat "$work/expired.err" >&2
    exit 1
fi
cat "$work/expired.err"
echo "PASS verify-ssh-proxy expired lookup fail-closed"
