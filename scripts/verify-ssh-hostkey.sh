#!/bin/sh
# Verifies phone-router-agent ssh-hostkey: out-of-band pin with trusted
# fingerprint, mode 0600 known_hosts, fail-closed unknown/mismatched keys,
# overlapping rotation stage and old-pin retirement. When sshd/ssh exist, uses
# throwaway temporary sshd instances to prove the strict config/known_hosts
# behavior; it never touches the real phone sshd.
set -eu

here=$(cd "$(dirname "$0")/.." && pwd)
cd "$here"

work=$(mktemp -d "${TMPDIR:-/tmp}/phone-router-ssh-hostkey.XXXXXX")
sshd_pids=
cleanup() {
    for pid in $sshd_pids; do
        kill "$pid" 2>/dev/null || true
        wait "$pid" 2>/dev/null || true
    done
    rm -rf "$work"
}
trap cleanup EXIT

fail() {
    echo "FAIL verify-ssh-hostkey: $1" >&2
    shift
    [ "$#" -eq 0 ] || echo "$*" >&2
    exit 1
}

(cd agent && go build -o "$work/phone-router-agent" ./cmd/phone-router-agent)
bin="$work/phone-router-agent"

old_key='ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIAuqBCgWGQDNj2NOqIuNGlDh01ijBBGggVpGzzcxJt7m'
new_key='ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIKdDAj4Dij7mzx9EHJNgpkQtAHLEZwkVWWSFn+n86sH/'
bad_key='ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAINsJJ9PDD1RxWmFDo2UibrXinSWV4MxUs6LhvOMBg+s6'
old_pub="$old_key verify@example"
new_pub="$new_key verify@example"
bad_pub="$bad_key verify@example"
old_fp='SHA256:x6EfWh3lw+Q5SXebt+lXhg6/QpxyFEU5BUalhLQjC2A'
new_fp='SHA256:i2HcYHe6Qb/9nhhn4lBbCBnbqG3pTDZoCXHZL6HKmnQ'
bad_fp='SHA256:4Ckr/fC9LIfBZBV/lDTnkF4izJfXgcEjIL01rEWojd0'

printf '%s\n' "$old_pub" > "$work/old.pub"
printf '%s\n' "$new_pub" > "$work/new.pub"
printf '%s\n' "$bad_pub" > "$work/bad.pub"
known="$work/known_hosts"

check_equal() {
    if [ "$1" != "$2" ]; then
        fail "$3" "got: $1" "want: $2"
    fi
}

expect_mode_600() {
    mode=$(python3 - "$1" <<'PY'
import os, stat, sys
print(oct(stat.S_IMODE(os.stat(sys.argv[1]).st_mode)))
PY
)
    check_equal "$mode" "0o600" "pin file mode"
}

out=$("$bin" ssh-hostkey pin \
    --known-hosts "$known" \
    --public-key "$work/old.pub" \
    --fingerprint "$old_fp")
check_equal "$out" "pinned alias=phone-router-ssh fingerprint=$old_fp" "pin output"
expect_mode_600 "$known"
check_equal "$(cat "$known")" "phone-router-ssh $old_key" "pin file content"

status=0
"$bin" ssh-hostkey pin \
    --known-hosts "$known" \
    --public-key "$work/old.pub" \
    --fingerprint "$old_fp" > "$work/dup.out" 2> "$work/dup.err" || status=$?
if [ "$status" -ne 1 ]; then
    fail "pin overwrote existing pin file with status $status"
fi

status=0
"$bin" ssh-hostkey pin \
    --known-hosts "$work/mismatch_known_hosts" \
    --public-key "$work/old.pub" \
    --fingerprint "$bad_fp" > "$work/mismatch.out" 2> "$work/mismatch.err" || status=$?
if [ "$status" -ne 1 ]; then
    fail "mismatched trusted fingerprint exit $status, want 1"
fi
if [ -e "$work/mismatch_known_hosts" ]; then
    fail "mismatched pin left a known_hosts file"
fi
grep -q 'fingerprint mismatch' "$work/mismatch.err" || fail "mismatch error missing fingerprint mismatch"

out=$("$bin" ssh-hostkey verify --known-hosts "$known" --server-key "$work/old.pub")
printf '%s' "$out" | grep -q 'verified alias=phone-router-ssh pins=1' || fail "verify summary wrong: $out"
printf '%s' "$out" | grep -q "matched=$old_fp" || fail "verify matched fingerprint wrong: $out"

status=0
"$bin" ssh-hostkey verify --known-hosts "$known" --server-key "$work/bad.pub" \
    > "$work/unknown.out" 2> "$work/unknown.err" || status=$?
if [ "$status" -ne 1 ]; then
    fail "unpinned server key exit $status, want 1"
fi
if [ -s "$work/unknown.out" ]; then
    fail "unpinned server key wrote to stdout"
fi
grep -q 'not pinned' "$work/unknown.err" || fail "unpinned key error missing not pinned"

out=$("$bin" ssh-hostkey stage-rotation \
    --known-hosts "$known" \
    --public-key "$work/new.pub" \
    --fingerprint "$new_fp")
check_equal "$out" "staged alias=phone-router-ssh added=$new_fp active=$old_fp,$new_fp" "stage-rotation output"
expect_mode_600 "$known"
if [ "$(wc -l < "$known" | tr -d ' ')" != "2" ]; then
    fail "stage-rotation did not write two overlapping lines"
fi
"$bin" ssh-hostkey verify --known-hosts "$known" --server-key "$work/old.pub" >/dev/null || \
    fail "old key rejected during overlap"
"$bin" ssh-hostkey verify --known-hosts "$known" --server-key "$work/new.pub" >/dev/null || \
    fail "new key rejected during overlap"

status=0
"$bin" ssh-hostkey retire-old --known-hosts "$known" --fingerprint "$bad_fp" \
    > "$work/retire_bad.out" 2> "$work/retire_bad.err" || status=$?
if [ "$status" -ne 1 ]; then
    fail "retire-old unknown fingerprint exit $status, want 1"
fi
if [ "$(wc -l < "$known" | tr -d ' ')" != "2" ]; then
    fail "failed retire-old changed the pin file"
fi

out=$("$bin" ssh-hostkey retire-old --known-hosts "$known" --fingerprint "$old_fp")
check_equal "$out" "retired alias=phone-router-ssh removed=$old_fp remaining=$new_fp" "retire-old output"
expect_mode_600 "$known"
check_equal "$(cat "$known")" "phone-router-ssh $new_key" "pin file after retire"
status=0
"$bin" ssh-hostkey verify --known-hosts "$known" --server-key "$work/old.pub" >/dev/null 2>&1 || status=$?
if [ "$status" -ne 1 ]; then
    fail "retired old key still accepted"
fi
"$bin" ssh-hostkey verify --known-hosts "$known" --server-key "$work/new.pub" >/dev/null || \
    fail "remaining new key rejected"

echo "PASS verify-ssh-hostkey CLI pin, fail-closed verify, overlap stage and retire"

if command -v sshd >/dev/null 2>&1 &&
    command -v ssh >/dev/null 2>&1 &&
    command -v ssh-keygen >/dev/null 2>&1; then
    mkdir -p "$work/sshd"
    ssh-keygen -q -t ed25519 -N '' -C 'host1@verify' -f "$work/sshd/host_key1"
    ssh-keygen -q -t ed25519 -N '' -C 'host2@verify' -f "$work/sshd/host_key2"
    ssh-keygen -q -t ed25519 -N '' -C 'client@verify' -f "$work/sshd/client_key"
    cp "$work/sshd/client_key.pub" "$work/sshd/authorized_keys"
    chmod 600 "$work/sshd/authorized_keys"

    port1=$(python3 - <<'PY'
import socket
sock = socket.socket()
sock.bind(("127.0.0.1", 0))
print(sock.getsockname()[1])
sock.close()
PY
)
    port2=$(python3 - <<'PY'
import socket
sock = socket.socket()
sock.bind(("127.0.0.1", 0))
print(sock.getsockname()[1])
sock.close()
PY
)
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
    write_sshd_config() {
        port=$1
        host_key=$2
        config=$3
        cat > "$config" <<EOF
Port $port
ListenAddress 127.0.0.1
HostKey $host_key
PidFile $config.pid
AuthorizedKeysFile $work/sshd/authorized_keys
PubkeyAuthentication yes
PasswordAuthentication no
KbdInteractiveAuthentication no
PermitEmptyPasswords no
StrictModes no
LogLevel ERROR
AllowTcpForwarding no
EOF
    }
    write_sshd_config "$port1" "$work/sshd/host_key1" "$work/sshd/sshd1_config"
    write_sshd_config "$port2" "$work/sshd/host_key2" "$work/sshd/sshd2_config"
    sshd -D -e -f "$work/sshd/sshd1_config" > "$work/sshd/sshd1.log" 2>&1 &
    sshd_pids="$sshd_pids $!"
    sshd -D -e -f "$work/sshd/sshd2_config" > "$work/sshd/sshd2.log" 2>&1 &
    sshd_pids="$sshd_pids $!"
    if wait_for_port "$port1" && wait_for_port "$port2"; then
        old_host_pub=$(awk '{print $1, $2}' "$work/sshd/host_key1.pub")
        old_host_fp=$(ssh-keygen -lf "$work/sshd/host_key1.pub" | awk '{print $2}')
        new_host_pub=$(awk '{print $1, $2}' "$work/sshd/host_key2.pub")
        new_host_fp=$(ssh-keygen -lf "$work/sshd/host_key2.pub" | awk '{print $2}')
        printf '%s\n' "$old_host_pub" > "$work/sshd/host1.pub"
        printf '%s\n' "$new_host_pub" > "$work/sshd/host2.pub"

        write_ssh_config() {
            port=$1
            config=$2
            sed \
                -e "s|HostName ssh.phone-router.invalid|HostName 127.0.0.1|" \
                -e "s|User your-user|User $(id -un)|" \
                -e "s|Port 22|Port $port|" \
                -e "/^[[:space:]]*ProxyCommand /d" \
                -e "s|UserKnownHostsFile ~/.ssh/phone_router_known_hosts|UserKnownHostsFile $work/sshd/known_hosts|" \
                -e "s|IdentityFile ~/.ssh/phone_router_ed25519|IdentityFile $work/sshd/client_key|" \
                config/ssh_config.example > "$config"
        }
        write_ssh_config "$port1" "$work/sshd/ssh1_config"
        write_ssh_config "$port2" "$work/sshd/ssh2_config"
        known="$work/sshd/known_hosts"
        "$bin" ssh-hostkey pin \
            --known-hosts "$known" \
            --public-key "$work/sshd/host1.pub" \
            --fingerprint "$old_host_fp" >/dev/null

        ssh -F "$work/sshd/ssh1_config" router-ssh 'printf SSH_OK' \
            > "$work/ssh1.out" 2> "$work/ssh1.err" || \
            fail "ssh with pinned host key failed" "$(cat "$work/ssh1.err")"
        if [ "$(cat "$work/ssh1.out")" != "SSH_OK" ]; then
            fail "ssh with pinned host key did not run command"
        fi

        status=0
        ssh -F "$work/sshd/ssh2_config" router-ssh 'printf SHOULD_NOT_RUN' \
            > "$work/ssh2.out" 2> "$work/ssh2.err" || status=$?
        if [ "$status" -eq 0 ]; then
            fail "ssh accepted a changed host key"
        fi
        grep -q 'Host key verification failed' "$work/ssh2.err" || \
            fail "changed host key did not fail closed with strict checking" "$(cat "$work/ssh2.err")"

        "$bin" ssh-hostkey stage-rotation \
            --known-hosts "$known" \
            --public-key "$work/sshd/host2.pub" \
            --fingerprint "$new_host_fp" >/dev/null
        ssh -F "$work/sshd/ssh2_config" router-ssh 'printf SSH_OK' \
            > "$work/ssh2.ok" 2> "$work/ssh2.ok.err" || \
            fail "ssh with overlapping new pin failed" "$(cat "$work/ssh2.ok.err")"
        if [ "$(cat "$work/ssh2.ok")" != "SSH_OK" ]; then
            fail "ssh with overlapping new pin did not run command"
        fi
        ssh -F "$work/sshd/ssh1_config" router-ssh 'printf SSH_OK' \
            > "$work/ssh1.ok" 2> "$work/ssh1.ok.err" || \
            fail "old host key rejected during overlap" "$(cat "$work/ssh1.ok.err")"

        "$bin" ssh-hostkey retire-old --known-hosts "$known" --fingerprint "$old_host_fp" >/dev/null
        ssh -F "$work/sshd/ssh2_config" router-ssh 'printf SSH_OK' \
            > "$work/ssh2.retired.ok" 2> "$work/ssh2.retired.err" || \
            fail "new host key rejected after retire" "$(cat "$work/ssh2.retired.err")"
        status=0
        ssh -F "$work/sshd/ssh1_config" router-ssh 'printf SHOULD_NOT_RUN' \
            > "$work/ssh1.retired.out" 2> "$work/ssh1.retired.err" || status=$?
        if [ "$status" -eq 0 ]; then
            fail "ssh accepted the retired old host key"
        fi
        grep -q 'Host key verification failed' "$work/ssh1.retired.err" || \
            fail "retired host key did not fail closed" "$(cat "$work/ssh1.retired.err")"
        echo "PASS verify-ssh-hostkey OpenSSH strict host-key checks"
    else
        echo "note: throwaway sshd did not start; skipped OpenSSH handshake checks" >&2
    fi
else
    echo "note: sshd/ssh/ssh-keygen unavailable; skipped OpenSSH handshake checks" >&2
fi

echo "PASS verify-ssh-hostkey"
