#!/usr/bin/env python3
"""Verify phone->owner commands: fake agent ACKs; a missing ACK escalates."""
import argparse
import base64
import json
import os
import socket
import ssl
import struct
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

OPCODE_TEXT = 0x1
OPCODE_CLOSE = 0x8
COMMAND_DEADLINE_MILLIS = 400
WAIT_TIMEOUT_SECONDS = 5.0
POLL_SECONDS = 0.02


def open_connection(url, token):
    parsed = urllib.parse.urlparse(url)
    host = parsed.hostname or "127.0.0.1"
    port = parsed.port or (443 if parsed.scheme == "wss" else 80)
    sock = socket.create_connection((host, port), timeout=5)
    if parsed.scheme == "wss":
        sock = ssl.create_default_context().wrap_socket(sock, server_hostname=host)
    key = base64.b64encode(os.urandom(16)).decode()
    path = parsed.path or "/"
    lines = [
        f"GET {path} HTTP/1.1",
        f"Host: {host}:{port}",
        "Upgrade: websocket",
        "Connection: Upgrade",
        f"Sec-WebSocket-Key: {key}",
        "Sec-WebSocket-Version: 13",
        f"Authorization: Bearer {token}",
    ]
    sock.sendall(("\r\n".join(lines) + "\r\n\r\n").encode("iso-8859-1"))
    status_line = read_head(sock).split("\r\n", 1)[0]
    if " 101 " not in status_line:
        sock.close()
        raise AssertionError(f"upgrade failed: {status_line}")
    return sock


def read_head(sock):
    data = b""
    while b"\r\n\r\n" not in data:
        chunk = sock.recv(4096)
        if not chunk:
            break
        data += chunk
    return data.split(b"\r\n\r\n", 1)[0].decode("iso-8859-1")


def send_frame(sock, opcode, payload):
    mask = os.urandom(4)
    header = bytearray([0x80 | opcode])
    length = len(payload)
    if length <= 125:
        header.append(0x80 | length)
    elif length <= 0xFFFF:
        header.append(0x80 | 126)
        header += struct.pack("!H", length)
    else:
        header.append(0x80 | 127)
        header += struct.pack("!Q", length)
    masked = bytes(byte ^ mask[i % 4] for i, byte in enumerate(payload))
    sock.sendall(bytes(header) + mask + masked)


def read_exact(sock, length):
    data = b""
    while len(data) < length:
        chunk = sock.recv(length - len(data))
        if not chunk:
            raise ConnectionError("connection closed inside a frame")
        data += chunk
    return data


def read_frame(sock):
    first, second = read_exact(sock, 2)
    opcode = first & 0x0F
    length = second & 0x7F
    if length == 126:
        length = struct.unpack("!H", read_exact(sock, 2))[0]
    elif length == 127:
        length = struct.unpack("!Q", read_exact(sock, 8))[0]
    if second & 0x80:
        raise ValueError("server frame must not be masked")
    return opcode, read_exact(sock, length)


def read_json_frame(sock):
    opcode, payload = read_frame(sock)
    if opcode != OPCODE_TEXT:
        raise AssertionError(f"expected text frame, got opcode={opcode}")
    return json.loads(payload.decode())


def await_agent_ready(sock):
    manifest = {
        "type": "manifest",
        "service": "ready",
        "tunnelOwner": "service",
        "prefer": [],
        "constraints": {},
        "upstream": "https://ready.example",
    }
    send_frame(sock, OPCODE_TEXT, json.dumps(manifest).encode())
    reply = read_json_frame(sock)
    if not reply.get("admitted"):
        raise AssertionError(f"agent socket not ready: {reply!r}")


def post_command(base_url, service, command, deadline):
    body = json.dumps(
        {"service": service, "command": command, "deadline": deadline}
    ).encode()
    request = urllib.request.Request(
        f"{base_url}/_verify/command",
        data=body,
        method="POST",
        headers={"Content-Type": "application/json"},
    )
    with urllib.request.urlopen(request, timeout=5) as response:
        if response.status != 200:
            raise AssertionError(f"order failed: HTTP {response.status}")
        return json.loads(response.read().decode())


def get_json(url):
    try:
        with urllib.request.urlopen(url, timeout=5) as response:
            return response.status, json.loads(response.read().decode())
    except urllib.error.HTTPError as error:
        return error.code, None


def close_socket(sock):
    send_frame(sock, OPCODE_CLOSE, struct.pack("!H", 1000))
    read_frame(sock)
    sock.close()


def wait_until(description, predicate):
    deadline = time.monotonic() + WAIT_TIMEOUT_SECONDS
    while time.monotonic() < deadline:
        result = predicate()
        if result:
            return result
        time.sleep(POLL_SECONDS)
    raise AssertionError(f"timed out waiting for {description}")


def verify_ack(url, base_url, token):
    sock = open_connection(url, token)
    try:
        await_agent_ready(sock)
        deadline = int(time.time() * 1000) + COMMAND_DEADLINE_MILLIS
        ordered = post_command(base_url, "herdr", "rotate-now", deadline)
        if ordered.get("type") != "command" or ordered.get("command") != "rotate-now":
            raise AssertionError(f"unexpected ordered command: {ordered}")
        if ordered.get("service") != "herdr" or ordered.get("deadline") != deadline:
            raise AssertionError(f"command fields wrong: {ordered}")

        received = read_json_frame(sock)
        if received != ordered:
            raise AssertionError(f"agent received different command: {received}")
        print(f"fake agent received command: {json.dumps(received, separators=(',', ':'))}")

        ack = {
            "type": "command.ack",
            "commandId": received["commandId"],
            "service": "herdr",
        }
        send_frame(sock, OPCODE_TEXT, json.dumps(ack).encode())
        print(f"fake agent sent ack: {json.dumps(ack, separators=(',', ':'))}")

        def sweeper_passed_deadline():
            _, state = get_json(f"{base_url}/_verify/status")
            if state.get("lastSweepAt", 0) >= deadline:
                return state
            return None

        wait_until(
            "deadline sweeper to pass the acked command deadline",
            sweeper_passed_deadline,
        )
        status, endpoint = get_json(f"{base_url}/_verify/endpoint/herdr")
        if status != 200:
            raise AssertionError(f"acked command escalated: HTTP {status}")
        _, state = get_json(f"{base_url}/_verify/status")
        if received["commandId"] in state.get("escalated", []):
            raise AssertionError(f"acked command listed as escalated: {state}")
        print(f"after deadline endpoint kept: {endpoint.get('endpoint')}")
        close_socket(sock)
    finally:
        sock.close()


def verify_no_ack(url, base_url, token):
    sock = open_connection(url, token)
    try:
        await_agent_ready(sock)
        deadline = int(time.time() * 1000) + COMMAND_DEADLINE_MILLIS
        ordered = post_command(base_url, "herdr", "teardown", deadline)
        received = read_json_frame(sock)
        if received != ordered:
            raise AssertionError(f"agent received different command: {received}")
        print(f"fake agent ignored command: {json.dumps(received, separators=(',', ':'))}")

        def escalated_with_withdrawn_endpoint():
            status, _ = get_json(f"{base_url}/_verify/endpoint/herdr")
            if status != 404:
                return None
            _, state = get_json(f"{base_url}/_verify/status")
            if received["commandId"] not in state.get("escalated", []):
                return None
            return state

        state = wait_until(
            "no-ACK command to withdraw the endpoint and escalate",
            escalated_with_withdrawn_endpoint,
        )
        print(f"no-ACK escalated: {json.dumps(state, separators=(',', ':'))}")
        close_socket(sock)
    finally:
        sock.close()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--url", required=True)
    parser.add_argument("--base-url", required=True)
    parser.add_argument("--token", required=True)
    args = parser.parse_args()
    verify_ack(args.url, args.base_url, args.token)
    verify_no_ack(args.url, args.base_url, args.token)
    print("PASS verify-command-channel")


if __name__ == "__main__":
    try:
        main()
    except Exception as error:
        print(f"FAIL verify-command-channel: {error}", file=sys.stderr)
        sys.exit(1)
