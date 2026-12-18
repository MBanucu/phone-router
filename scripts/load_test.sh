#!/bin/sh
# Load test for the phone-router HTTP server: holds MAX_CONNECTIONS slow
# connections, checks that the worker thread count stays bounded and that an
# over-cap request gets 503 Service Unavailable.
set -eu

device=${ANDROID_SERIAL:-127.0.0.1:5555}
port=${PORT:-8787}
cap=${CONNECTION_CAP:-64}
package=dev.mbanucu.phonerouter

pid=$(adb -s "$device" shell pidof "$package" | tr -d '\r' | awk '{print $1}')
[ -n "$pid" ] || { echo "error: $package is not running on $device" >&2; exit 1; }

python3 - "$device" "$pid" "$port" "$cap" <<'PY'
import socket
import subprocess
import sys
import time

device, pid, port, cap = sys.argv[1], sys.argv[2], int(sys.argv[3]), int(sys.argv[4])


def worker_threads():
    output = subprocess.check_output(
        ["adb", "-s", device, "shell", f"cat /proc/{pid}/task/*/comm"],
        text=True,
    )
    return sum(1 for name in output.splitlines() if name.strip().startswith("http-connection"))


def open_partial():
    sock = socket.create_connection(("127.0.0.1", port), timeout=3)
    sock.sendall(b"GET /_health HTTP/1.1\r\nHost: localhost\r\n")
    return sock


def status_line():
    sock = socket.create_connection(("127.0.0.1", port), timeout=3)
    try:
        sock.sendall(b"GET /_health HTTP/1.1\r\nHost: localhost\r\n\r\n")
        return sock.recv(256).split(b"\r\n", 1)[0].decode("iso-8859-1")
    finally:
        sock.close()


held = []
try:
    for _ in range(cap + 16):
        held.append(open_partial())

    deadline = time.monotonic() + 5
    workers = worker_threads()
    while workers < cap and time.monotonic() < deadline:
        time.sleep(0.1)
        workers = worker_threads()
    time.sleep(0.3)

    over_cap = status_line()
    workers_after = worker_threads()

    print(f"worker threads: {workers_after} (cap {cap})")
    print(f"over-cap request: {over_cap}")

    if workers_after > cap:
        raise SystemExit(f"FAIL: {workers_after} worker threads exceed cap {cap}")
    if not over_cap.startswith("HTTP/1.1 503 "):
        raise SystemExit(f"FAIL: over-cap request returned {over_cap!r}")
    print("PASS load_test")
finally:
    for sock in held:
        sock.close()
PY
