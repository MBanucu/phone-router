#!/usr/bin/env python3
"""Verify a two-subscriber ACK handover: flips, ACKs, retires; missing ACK retires at deadline."""
import argparse
import base64
import json
import os
import socket
import ssl
import struct
import sys
import time
import urllib.parse
import urllib.request

OPCODE_TEXT = 0x1
OPCODE_CLOSE = 0x8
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
    ]
    if token:
        lines.append(f"Authorization: Bearer {token}")
    sock.sendall(("\r\n".join(lines) + "\r\n\r\n").encode("iso-8859-1"))
    head = read_head(sock)
    status_line, *header_lines = head.split("\r\n")
    return sock, status_line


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


def read_json(sock):
    opcode, payload = read_frame(sock)
    if opcode != OPCODE_TEXT:
        raise AssertionError(f"expected text frame, got opcode={opcode}")
    return json.loads(payload.decode())


def open_subscriber(url, token, service):
    sock, status_line = open_connection(url, token)
    if " 101 " not in status_line:
        raise AssertionError(f"upgrade failed: {status_line}")
    send_frame(sock, OPCODE_TEXT, json.dumps({"services": [service]}).encode())
    ack = read_json(sock)
    if ack.get("type") != "subscribed" or ack.get("services") != [service]:
        raise AssertionError(f"unexpected subscribe ack: {ack}")
    snapshot = read_json(sock)
    if snapshot.get("type") != "snapshot":
        raise AssertionError(f"expected snapshot, got {snapshot}")
    return sock


def trigger_handover(base_url, endpoint, deadline_ms, drain_ms):
    body = json.dumps(
        {
            "endpoint": endpoint,
            "ackDeadlineMs": deadline_ms,
            "drainGraceMs": drain_ms,
        }
    ).encode()
    request = urllib.request.Request(
        f"{base_url}/_verify/handover",
        data=body,
        method="POST",
        headers={"Content-Type": "application/json"},
    )
    with urllib.request.urlopen(request, timeout=5) as response:
        if response.status != 200:
            raise AssertionError(f"handover failed: HTTP {response.status}")
        started = json.loads(response.read().decode())
    return started


def get_endpoint(base_url):
    with urllib.request.urlopen(f"{base_url}/_verify/endpoint/herdr", timeout=5) as response:
        if response.status != 200:
            raise AssertionError(f"endpoint lookup failed: HTTP {response.status}")
        return json.loads(response.read().decode())


def read_changed(sock, started, endpoint, expected_endpoint):
    message = read_json(sock)
    if message.get("type") != "endpoint.changed":
        raise AssertionError(f"expected endpoint.changed, got {message}")
    if message.get("handoverId") != started["handoverId"]:
        raise AssertionError(f"event names wrong handover: {message}")
    if message.get("generation") != endpoint["generation"]:
        raise AssertionError(f"event names wrong generation: {message}")
    if message.get("endpoint") != expected_endpoint:
        raise AssertionError(f"event names wrong endpoint: {message}")
    if message.get("reason") != "rotation":
        raise AssertionError(f"event missing rotation reason: {message}")
    if message.get("ackRequired") is not True:
        raise AssertionError(f"event must require an ACK: {message}")
    if not isinstance(message.get("ackDeadline"), int):
        raise AssertionError(f"event missing ackDeadline: {message}")
    if not isinstance(message.get("seq"), int):
        raise AssertionError(f"event missing seq: {message}")
    return message


def read_retired(sock, started, old_generation, old_endpoint):
    message = read_json(sock)
    if message.get("type") != "endpoint.retired":
        raise AssertionError(f"expected endpoint.retired, got {message}")
    if message.get("handoverId") != started["handoverId"]:
        raise AssertionError(f"retirement names wrong handover: {message}")
    if message.get("generation") != old_generation:
        raise AssertionError(f"retirement names wrong generation: {message}")
    if message.get("endpoint") != old_endpoint:
        raise AssertionError(f"retirement names wrong endpoint: {message}")
    if message.get("reason") != "rotation":
        raise AssertionError(f"retirement missing reason: {message}")
    if not isinstance(message.get("seq"), int):
        raise AssertionError(f"retirement missing seq: {message}")
    return message


def close_subscriber(sock):
    send_frame(sock, OPCODE_CLOSE, struct.pack("!H", 1000))
    read_frame(sock)
    sock.close()


def subscriber_count(base_url):
    with urllib.request.urlopen(f"{base_url}/_verify/subscribers", timeout=5) as response:
        if response.status != 200:
            raise AssertionError(f"subscriber lookup failed: HTTP {response.status}")
        return json.loads(response.read().decode())["subscribers"]


def wait_for_no_subscribers(base_url):
    deadline = time.monotonic() + WAIT_TIMEOUT_SECONDS
    while time.monotonic() < deadline:
        if subscriber_count(base_url) == 0:
            return
        time.sleep(POLL_SECONDS)
    raise AssertionError("subscribers did not disconnect before timeout")


def verify_all_ack(url, base_url, token, service):
    first = open_subscriber(url, token, service)
    second = open_subscriber(url, token, service)
    try:
        started = trigger_handover(base_url, "https://herdr-two.example", 5000, 0)
        print(f"handover started: {json.dumps(started, separators=(',', ':'))}")
        claims = read_changed(first, started, started, "https://herdr-two.example")
        read_changed(second, started, started, "https://herdr-two.example")
        print(f"subscriber 1 got: {json.dumps(claims, separators=(',', ':'))}")
        print(f"subscriber 2 got: {json.dumps(claims, separators=(',', ':'))}")

        ack = {
            "type": "endpoint.ack",
            "handoverId": started["handoverId"],
            "service": service,
            "activeSessionsOnOld": 1,
        }
        send_frame(first, OPCODE_TEXT, json.dumps(ack).encode())
        send_frame(second, OPCODE_TEXT, json.dumps(ack).encode())
        print(f"both subscribers acked: {json.dumps(ack, separators=(',', ':'))}")

        retired = read_retired(first, started, 1, "https://herdr.example")
        read_retired(second, started, 1, "https://herdr.example")
        if retired.get("missingSubscribers"):
            raise AssertionError(f"all-ack retirement lists missing: {retired}")
        print(f"retired: {json.dumps(retired, separators=(',', ':'))}")

        endpoint = get_endpoint(base_url)
        if endpoint.get("generation") != 2 or endpoint.get("endpoint") != "https://herdr-two.example":
            raise AssertionError(f"registry kept wrong endpoint: {endpoint}")
        if "fallback" in endpoint:
            raise AssertionError(f"retirement kept old fallback: {endpoint}")
        print(f"registry after retire: {json.dumps(endpoint, separators=(',', ':'))}")
    finally:
        close_subscriber(first)
        close_subscriber(second)
    wait_for_no_subscribers(base_url)


def verify_deadline_missing_ack(url, base_url, token, service):
    first = open_subscriber(url, token, service)
    second = open_subscriber(url, token, service)
    try:
        started = trigger_handover(base_url, "https://herdr-three.example", 500, 1000)
        print(f"deadline handover started: {json.dumps(started, separators=(',', ':'))}")
        read_changed(first, started, started, "https://herdr-three.example")
        read_changed(second, started, started, "https://herdr-three.example")

        ack = {
            "type": "endpoint.ack",
            "handoverId": started["handoverId"],
            "service": service,
            "activeSessionsOnOld": 0,
        }
        send_frame(first, OPCODE_TEXT, json.dumps(ack).encode())
        print(f"only subscriber 1 acked: {json.dumps(ack, separators=(',', ':'))}")

        retired = read_retired(first, started, 2, "https://herdr-two.example")
        read_retired(second, started, 2, "https://herdr-two.example")
        missing = retired.get("missingSubscribers")
        if not isinstance(missing, list) or len(missing) != 1:
            raise AssertionError(f"deadline retirement must list one missing ACKer: {retired}")
        print(f"deadline retired with missing ACKer: {json.dumps(retired, separators=(',', ':'))}")

        endpoint = get_endpoint(base_url)
        if endpoint.get("generation") != 3 or endpoint.get("endpoint") != "https://herdr-three.example":
            raise AssertionError(f"registry kept wrong endpoint: {endpoint}")
        if "fallback" in endpoint:
            raise AssertionError(f"deadline retirement kept old fallback: {endpoint}")
    finally:
        close_subscriber(first)
        close_subscriber(second)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--url", required=True)
    parser.add_argument("--base-url", required=True)
    parser.add_argument("--token", required=True)
    parser.add_argument("--service", default="herdr")
    args = parser.parse_args()
    verify_all_ack(args.url, args.base_url, args.token, args.service)
    verify_deadline_missing_ack(args.url, args.base_url, args.token, args.service)
    print("PASS verify-handover")


if __name__ == "__main__":
    try:
        main()
    except Exception as error:
        print(f"FAIL verify-handover: {error}", file=sys.stderr)
        sys.exit(1)
