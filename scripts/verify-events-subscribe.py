#!/usr/bin/env python3
"""Verify /_events: token auth, WebSocket upgrade, per-service ACL, and subscribe snapshot."""
import argparse
import base64
import hashlib
import json
import os
import socket
import ssl
import struct
import sys
import urllib.parse

GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
OPCODE_TEXT = 0x1
OPCODE_CLOSE = 0x8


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
    ]
    if token:
        lines.append(f"Authorization: Bearer {token}")
    sock.sendall(("\r\n".join(lines) + "\r\n\r\n").encode("iso-8859-1"))
    head = read_head(sock)
    status_line, *header_lines = head.split("\r\n")
    headers = {}
    for line in header_lines:
        if ":" in line:
            name, value = line.split(":", 1)
            headers[name.strip().lower()] = value.strip()
    return sock, status_line, headers, key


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


def close_status(payload):
    if len(payload) < 2:
        raise AssertionError("close frame without status code")
    return struct.unpack("!H", payload[:2])[0]


def verify_unauthorized(url):
    sock, status_line, headers, _ = open_connection(url, None)
    sock.close()
    if " 401 " not in status_line:
        raise AssertionError(f"unauthenticated upgrade: expected 401, got {status_line}")
    if headers.get("www-authenticate") != "Bearer":
        raise AssertionError(f"missing Bearer challenge: {headers}")
    print(f"unauthorized: {status_line}")


def verify_refused(url, token, service):
    sock, status_line, _, _ = open_connection(url, token)
    try:
        if " 101 " not in status_line:
            raise AssertionError(f"upgrade failed: {status_line}")
        send_frame(sock, OPCODE_TEXT, json.dumps({"services": [service]}).encode())
        opcode, payload = read_frame(sock)
        if opcode != OPCODE_TEXT:
            raise AssertionError(f"expected error text frame, got opcode={opcode}")
        error = json.loads(payload.decode())
        if error.get("type") != "error" or error.get("code") != "forbidden":
            raise AssertionError(f"expected forbidden error, got {error}")
        if error.get("service") != service:
            raise AssertionError(f"error names wrong service: {error}")
        opcode, payload = read_frame(sock)
        if opcode != OPCODE_CLOSE or close_status(payload) != 1008:
            raise AssertionError(f"expected close 1008, got opcode={opcode} payload={payload!r}")
        print(f"refused service {service}: {error}")
    finally:
        sock.close()


def verify_subscribed(url, token, service):
    sock, status_line, _, _ = open_connection(url, token)
    try:
        if " 101 " not in status_line:
            raise AssertionError(f"upgrade failed: {status_line}")
        send_frame(sock, OPCODE_TEXT, json.dumps({"services": [service]}).encode())
        opcode, payload = read_frame(sock)
        if opcode != OPCODE_TEXT:
            raise AssertionError(f"expected subscribed text frame, got opcode={opcode}")
        ack = json.loads(payload.decode())
        if ack.get("type") != "subscribed" or ack.get("services") != [service]:
            raise AssertionError(f"unexpected subscribe ack: {ack}")
        print(f"subscribed service {service}: {ack}")
        opcode, payload = read_frame(sock)
        if opcode != OPCODE_TEXT:
            raise AssertionError(f"expected snapshot text frame, got opcode={opcode}")
        snapshot = json.loads(payload.decode())
        if snapshot.get("type") != "snapshot":
            raise AssertionError(f"expected snapshot first, got {snapshot}")
        entries = snapshot.get("services")
        if not isinstance(entries, list) or [entry.get("service") for entry in entries] != [service]:
            raise AssertionError(f"unexpected snapshot services: {snapshot}")
        if not isinstance(entries[0].get("generation"), int):
            raise AssertionError(f"snapshot missing generation: {snapshot}")
        print(f"snapshot service {service}: {snapshot}")
        send_frame(sock, OPCODE_CLOSE, struct.pack("!H", 1000))
        opcode, _ = read_frame(sock)
        if opcode != OPCODE_CLOSE:
            raise AssertionError(f"expected close frame, got opcode={opcode}")
    finally:
        sock.close()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--url",
        default=os.environ.get("PHONE_ROUTER_URL", "ws://127.0.0.1:8787/_events"),
    )
    parser.add_argument("--token", default=os.environ.get("PHONE_ROUTER_TOKEN"))
    parser.add_argument("--unauthorized-service", default="herdr")
    parser.add_argument("--authorized-service")
    args = parser.parse_args()
    if not args.token:
        parser.error("pass --token or set PHONE_ROUTER_TOKEN")
    verify_unauthorized(args.url)
    verify_refused(args.url, args.token, args.unauthorized_service)
    if args.authorized_service:
        verify_subscribed(args.url, args.token, args.authorized_service)
    print("PASS verify-events-subscribe")


if __name__ == "__main__":
    try:
        main()
    except Exception as error:
        print(f"FAIL verify-events-subscribe: {error}", file=sys.stderr)
        sys.exit(1)
