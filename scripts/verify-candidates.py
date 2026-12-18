#!/usr/bin/env python3
"""Verify resolve output and candidates.changed events across a hotspot toggle."""
import argparse
import base64
import json
import os
import socket
import struct
import sys
import urllib.parse
import urllib.request

OPCODE_TEXT = 0x1
OPCODE_CLOSE = 0x8


def get_json(url, token=None):
    headers = {}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    request = urllib.request.Request(url, headers=headers, method="GET")
    with urllib.request.urlopen(request, timeout=5) as response:
        if response.status != 200:
            raise AssertionError(f"GET {url} failed: HTTP {response.status}")
        return json.loads(response.read().decode())


def post_json(url):
    request = urllib.request.Request(url, data=b"", method="POST")
    with urllib.request.urlopen(request, timeout=5) as response:
        if response.status != 200:
            raise AssertionError(f"POST {url} failed: HTTP {response.status}")
        return json.loads(response.read().decode())


def open_connection(url, token):
    parsed = urllib.parse.urlparse(url)
    host = parsed.hostname or "127.0.0.1"
    port = parsed.port or 80
    sock = socket.create_connection((host, port), timeout=5)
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
    status_line = read_head(sock).split("\r\n")[0]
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


def read_message(sock):
    opcode, payload = read_frame(sock)
    if opcode != OPCODE_TEXT:
        raise AssertionError(f"expected text frame, got opcode={opcode}")
    return json.loads(payload.decode())


def read_event(sock):
    for _ in range(10):
        message = read_message(sock)
        if message.get("type") == "candidates.changed":
            return message
        print(f"skipped {message.get('type')} frame")
    raise AssertionError("no candidates.changed event arrived")


def candidate_kinds(resolve):
    return [candidate.get("kind") for candidate in resolve.get("candidates", [])]


def show(label, resolve):
    print(f"{label}: {json.dumps(resolve, separators=(',', ':'))}")


def verify(base_url, token, service):
    resolve_url = f"{base_url}/_resolve/{service}"
    before = get_json(resolve_url, token)
    show("resolve before toggle", before)
    if candidate_kinds(before) != ["tunnel"]:
        raise AssertionError(f"unexpected candidates before toggle: {before}")

    ws_url = base_url.replace("http://", "ws://") + "/_events"
    sock = open_connection(ws_url, token)
    try:
        send_frame(sock, OPCODE_TEXT, json.dumps({"services": [service]}).encode())
        ack = read_message(sock)
        if ack.get("type") != "subscribed":
            raise AssertionError(f"unexpected subscribe ack: {ack}")
        snapshot = read_message(sock)
        if snapshot.get("type") != "snapshot":
            raise AssertionError(f"expected snapshot, got {snapshot}")

        post_json(f"{base_url}/_verify/hotspot-on")
        on_event = read_event(sock)
        print(
            "event on hotspot on: "
            + json.dumps(on_event, separators=(",", ":"))
        )
        on_kinds = [c.get("kind") for c in on_event.get("candidates", [])]
        if on_kinds != ["hotspot", "tunnel"]:
            raise AssertionError(f"event after hotspot on has wrong candidates: {on_event}")
        hotspot = on_event["candidates"][0]
        if hotspot.get("address") != "192.168.43.10:7681":
            raise AssertionError(f"wrong hotspot address: {hotspot}")

        after_on = get_json(resolve_url, token)
        show("resolve after hotspot on", after_on)
        if candidate_kinds(after_on) != ["hotspot", "tunnel"]:
            raise AssertionError(f"unexpected candidates after hotspot on: {after_on}")
        unauthorized = get_json(resolve_url)
        if candidate_kinds(unauthorized) != ["tunnel"]:
            raise AssertionError(f"unauthorized caller saw local candidate: {unauthorized}")

        post_json(f"{base_url}/_verify/hotspot-off")
        off_event = read_event(sock)
        print(
            "event on hotspot off: "
            + json.dumps(off_event, separators=(",", ":"))
        )
        off_kinds = [c.get("kind") for c in off_event.get("candidates", [])]
        if off_kinds != ["tunnel"]:
            raise AssertionError(f"event after hotspot off has wrong candidates: {off_event}")

        after_off = get_json(resolve_url, token)
        show("resolve after hotspot off", after_off)
        if candidate_kinds(after_off) != ["tunnel"]:
            raise AssertionError(f"unexpected candidates after hotspot off: {after_off}")

        send_frame(sock, OPCODE_CLOSE, struct.pack("!H", 1000))
        read_frame(sock)
    finally:
        sock.close()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base-url", required=True)
    parser.add_argument("--token", required=True)
    parser.add_argument("--service", default="herdr")
    args = parser.parse_args()
    verify(args.base_url, args.token, args.service)
    print("PASS verify-candidates")


if __name__ == "__main__":
    try:
        main()
    except Exception as error:
        print(f"FAIL verify-candidates: {error}", file=sys.stderr)
        sys.exit(1)
