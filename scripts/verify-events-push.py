#!/usr/bin/env python3
"""Verify /_events pushes endpoint.changed to a subscriber after a flip."""
import argparse
import base64
import json
import os
import socket
import ssl
import struct
import sys
import urllib.parse
import urllib.request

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
    return sock, status_line, headers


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


def trigger_flip(flip_url):
    request = urllib.request.Request(flip_url, data=b"", method="POST")
    with urllib.request.urlopen(request, timeout=5) as response:
        if response.status != 200:
            raise AssertionError(f"flip failed: HTTP {response.status}")
        print(f"flip triggered: {response.read().decode()}")


def read_event(sock):
    for _ in range(5):
        opcode, payload = read_frame(sock)
        if opcode != OPCODE_TEXT:
            raise AssertionError(f"expected text event frame, got opcode={opcode}")
        message = json.loads(payload.decode())
        if message.get("type") == "endpoint.changed":
            return message
        print(f"skipped {message.get('type')} frame")
    raise AssertionError("no endpoint.changed event arrived")


def verify(url, token, service, flip_url, expected_endpoint):
    sock, status_line, _ = open_connection(url, token)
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
        trigger_flip(flip_url)
        event = read_event(sock)
        if event.get("service") != service:
            raise AssertionError(f"event names wrong service: {event}")
        if expected_endpoint and event.get("endpoint") != expected_endpoint:
            raise AssertionError(f"event has wrong endpoint: {event}")
        if not isinstance(event.get("seq"), int) or event["seq"] < 2:
            raise AssertionError(f"event has wrong seq: {event}")
        print(f"received endpoint.changed: {json.dumps(event, separators=(',', ':'))}")
        send_frame(sock, OPCODE_CLOSE, struct.pack("!H", 1000))
        read_frame(sock)
    finally:
        sock.close()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--url",
        default=os.environ.get("PHONE_ROUTER_URL", "ws://127.0.0.1:8787/_events"),
    )
    parser.add_argument("--token", default=os.environ.get("PHONE_ROUTER_TOKEN"))
    parser.add_argument("--service", default="herdr")
    parser.add_argument("--flip-url", required=True)
    parser.add_argument("--expected-endpoint")
    args = parser.parse_args()
    if not args.token:
        parser.error("pass --token or set PHONE_ROUTER_TOKEN")
    verify(args.url, args.token, args.service, args.flip_url, args.expected_endpoint)
    print("PASS verify-events-push")


if __name__ == "__main__":
    try:
        main()
    except Exception as error:
        print(f"FAIL verify-events-push: {error}", file=sys.stderr)
        sys.exit(1)
