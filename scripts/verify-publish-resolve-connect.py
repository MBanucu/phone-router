#!/usr/bin/env python3
"""Drive the Epic 10 publish-resolve-connect smoke flow on loopback."""
import argparse
import http.client
import json
import os
import signal
import socket
import struct
import subprocess
import sys
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

DIRECTORY_NAME = "site.dir"
LOCAL_SERVICE = "site"
REGISTRAR_HOST = "domain-register.dir"
GADGET = "publisher-a"
RESOLVER_GADGET = "resolver-c"
REGISTRAR_KEY = "verify-epic10-registrar-key"
TUNNEL_ENDPOINT = "https://epic10-smoke.trycloudflare.com"
ORIGIN_BODY = b"epic10-origin-ok\n"
CLIENT_PATH = "/epic10?check=1"
LOCAL_PROXY_SUFFIX = ".dir"
POLL_SECONDS = 0.05
DEFAULT_TIMEOUT = 8.0
PROCESS_STOP_TIMEOUT = 3.0


class SmokeError(Exception):
    def __init__(self, stage, reason):
        super().__init__(f"{stage}: {reason}")
        self.stage = stage
        self.reason = reason


def require(condition, stage, reason):
    if not condition:
        raise SmokeError(stage, reason)


def read_text(path):
    try:
        return path.read_text(encoding="utf-8", errors="replace")
    except OSError:
        return ""


def redact(text, secrets):
    for secret in secrets:
        if secret:
            text = text.replace(secret, "[REDACTED]")
    return text


def log_tails(paths, secrets):
    details = []
    for path in paths:
        text = redact(read_text(path), secrets)
        if text:
            tail = text[-1500:].strip()
            if tail:
                details.append(f"{path.name}: {tail}")
    return " | ".join(details)


def stop_process(process):
    if process is None or process.poll() is not None:
        return
    process.terminate()
    try:
        process.wait(timeout=PROCESS_STOP_TIMEOUT)
    except subprocess.TimeoutExpired:
        process.kill()
        process.wait(timeout=2)


def start_process(args, env, stdout_path, stderr_path):
    with stdout_path.open("wb") as stdout, stderr_path.open("wb") as stderr:
        return subprocess.Popen(args, env=env, stdout=stdout, stderr=stderr)


def process_alive(pid):
    if not pid or pid <= 0:
        return False
    try:
        stat = Path(f"/proc/{pid}/stat").read_text(encoding="utf-8")
    except OSError:
        return False
    end = stat.rfind(")")
    if end < 0 or end + 2 >= len(stat):
        return False
    return stat[end + 2] not in ("Z", "X")


def read_pid(path):
    try:
        value = path.read_text(encoding="utf-8").strip()
        return int(value) if value else None
    except (OSError, ValueError):
        return None


def reserve_port(used, require_udp=False):
    for _ in range(100):
        tcp = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        udp = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        try:
            tcp.bind(("127.0.0.1", 0))
            port = tcp.getsockname()[1]
            if port in used:
                continue
            if require_udp:
                udp.bind(("127.0.0.1", port))
            used.add(port)
            return port
        except OSError:
            continue
        finally:
            tcp.close()
            if require_udp:
                udp.close()
    raise SmokeError("setup", "could not reserve a free loopback port")


def encode_dns_name(name):
    out = bytearray()
    for label in name.rstrip(".").split("."):
        encoded = label.encode("ascii")
        out.append(len(encoded))
        out.extend(encoded)
    out.append(0)
    return bytes(out)


def dns_query_packet(query_id, name, qtype=1):
    header = struct.pack("!HHHHHH", query_id, 0x0100, 1, 0, 0, 0)
    question = encode_dns_name(name) + struct.pack("!HH", qtype, 1)
    return header + question


def skip_dns_name(packet, offset):
    length = packet[offset]
    if length & 0xC0 == 0xC0:
        return offset + 2
    while length:
        offset += 1 + length
        length = packet[offset]
    return offset + 1


def parse_dns_response(packet, query_id):
    require(len(packet) >= 12, "dns", "response shorter than DNS header")
    received_id, flags, questions, answers, _, _ = struct.unpack("!HHHHHH", packet[:12])
    require(received_id == query_id, "dns", f"response id {received_id} != {query_id}")
    require(flags & 0x8000 != 0, "dns", "response is not a DNS reply")
    offset = 12
    for _ in range(questions):
        offset = skip_dns_name(packet, offset)
        offset += 4
    addresses = []
    for _ in range(answers):
        offset = skip_dns_name(packet, offset)
        rtype, rclass, _, rdlength = struct.unpack("!HHIH", packet[offset : offset + 10])
        offset += 10
        rdata = packet[offset : offset + rdlength]
        offset += rdlength
        if rtype == 1 and rclass == 1 and rdlength == 4:
            addresses.append(socket.inet_ntoa(rdata))
    return flags & 0x000F, addresses


def exchange_dns(port, query_id, name, timeout=DEFAULT_TIMEOUT):
    packet = dns_query_packet(query_id, name)
    connection = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    connection.settimeout(timeout)
    try:
        connection.sendto(packet, ("127.0.0.1", port))
        response, _ = connection.recvfrom(4096)
    except OSError as error:
        raise SmokeError("dns", f"{name}: {error}") from error
    finally:
        connection.close()
    return parse_dns_response(response, query_id)


def http_request(port, method, path, headers=None, body=None, timeout=DEFAULT_TIMEOUT):
    connection = http.client.HTTPConnection("127.0.0.1", port, timeout=timeout)
    try:
        connection.request(method, path, body=body, headers=headers or {})
        response = connection.getresponse()
        data = response.read()
        return response.status, {k.lower(): v for k, v in response.getheaders()}, data
    except OSError as error:
        raise SmokeError("http", f"{method} {path}: {error}") from error
    finally:
        connection.close()


class OriginServer(ThreadingHTTPServer):
    allow_reuse_address = True

    def __init__(self, handler):
        super().__init__(("127.0.0.1", 0), handler)
        self.requests = []
        self.request_lock = threading.Lock()

    def record(self, method, path, host):
        with self.request_lock:
            self.requests.append((method, path, host))

    def snapshot(self):
        with self.request_lock:
            return list(self.requests)


class OriginHandler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def do_HEAD(self):
        self.server.record("HEAD", self.path, self.headers.get("Host", ""))
        self.send_response(200)
        self.send_header("Content-Length", str(len(ORIGIN_BODY)))
        self.send_header("Connection", "close")
        self.end_headers()
        self.close_connection = True

    def do_GET(self):
        self.server.record("GET", self.path, self.headers.get("Host", ""))
        self.send_response(200)
        self.send_header("Content-Type", "text/plain; charset=utf-8")
        self.send_header("Content-Length", str(len(ORIGIN_BODY)))
        self.send_header("Connection", "close")
        self.end_headers()
        self.wfile.write(ORIGIN_BODY)
        self.close_connection = True

    def log_message(self, format, *args):
        return


class SmokeRun:
    def __init__(self, args):
        self.args = args
        self.work = Path(args.work_dir)
        self.processes = []
        self.secrets = []
        self.env = os.environ.copy()
        self.origin = OriginServer(OriginHandler)
        self.origin_thread = threading.Thread(target=self.origin.serve_forever, daemon=True)
        self.origin_port = self.origin.server_address[1]
        self.origin_url = f"http://127.0.0.1:{self.origin_port}"
        self.fixture_out = self.work / "fixture.out"
        self.fixture_err = self.work / "fixture.err"
        self.publisher_out = self.work / "publisher.out"
        self.publisher_err = self.work / "publisher.err"
        self.resolver_out = self.work / "resolver.out"
        self.resolver_err = self.work / "resolver.err"
        self.proxy_out = self.work / "proxy.out"
        self.proxy_err = self.work / "proxy.err"
        self.fixture_logs = (self.fixture_out, self.fixture_err)
        self.publisher_logs = (self.publisher_out, self.publisher_err)
        self.resolver_logs = (self.resolver_out, self.resolver_err)
        self.proxy_logs = (self.proxy_out, self.proxy_err)
        self.fixture_pid = None
        self.publisher_pid = None
        self.tunnel_pid_file = self.work / "tunnel.pid"
        self.tunnel_child_pid_file = self.work / "tunnel-child.pid"

    def wait_condition(
        self, stage, description, predicate, timeout=DEFAULT_TIMEOUT, processes=(), logs=()
    ):
        deadline = time.monotonic() + timeout
        last_error = None
        while time.monotonic() < deadline:
            for process in processes:
                if process.poll() is not None:
                    raise SmokeError(
                        stage,
                        f"{description}: process exited {process.returncode}"
                        + self.logs_suffix(logs),
                    )
            try:
                result = predicate()
                if result:
                    return result
            except SmokeError:
                raise
            except Exception as error:
                last_error = error
            time.sleep(POLL_SECONDS)
        detail = description
        if last_error is not None:
            detail += f" ({type(last_error).__name__}: {last_error})"
        raise SmokeError(stage, detail + self.logs_suffix(logs))

    def logs_suffix(self, logs):
        details = log_tails(logs, self.secrets)
        return f" [{details}]" if details else ""

    def spawn(self, stage, args, env, stdout_path, stderr_path):
        try:
            process = start_process(args, env, stdout_path, stderr_path)
        except OSError as error:
            raise SmokeError(stage, f"start {args[0]}: {error}") from error
        self.processes.append(process)
        return process

    def write_file(self, name, content, mode=0o600):
        path = self.work / name
        path.write_text(content, encoding="utf-8")
        path.chmod(mode)
        return path

    def start_fixture(self):
        process = self.spawn(
            "directory",
            [
                "java",
                "-cp",
                self.args.classpath,
                self.args.fixture_class,
                self.origin_url,
            ],
            self.env,
            self.fixture_out,
            self.fixture_err,
        )
        line = self.wait_condition(
            "directory",
            "directory fixture did not print READY",
            lambda: next(
                (
                    item
                    for item in read_text(self.fixture_out).splitlines()
                    if item.startswith("READY ")
                ),
                None,
            ),
            timeout=10.0,
            processes=(process,),
            logs=self.fixture_logs,
        )
        parts = line.split()
        require(len(parts) == 3, "directory", f"malformed READY line: {line}")
        token = parts[2]
        self.secrets.extend([token, REGISTRAR_KEY])
        return int(parts[1]), token

    def write_fake_cloudflared(self):
        bin_dir = self.work / "bin"
        bin_dir.mkdir(parents=True, exist_ok=True)
        script = bin_dir / "cloudflared"
        script.write_text(
            "#!/bin/sh\n"
            'echo $$ > "$FAKE_TUNNEL_PID_FILE"\n'
            "sleep 300 &\n"
            'echo $! > "$FAKE_TUNNEL_CHILD_PID_FILE"\n'
            "printf 'starting fake cloudflared\\n"
            f"{TUNNEL_ENDPOINT}\\n'\n"
            "wait\n",
            encoding="utf-8",
        )
        script.chmod(0o755)
        return bin_dir

    def publisher_env(self, token, bin_dir):
        env = self.env.copy()
        env["PATH"] = str(bin_dir) + os.pathsep + env.get("PATH", "")
        env["PHONE_ROUTER_AGENT_TOKEN"] = token
        env["FAKE_TUNNEL_PID_FILE"] = str(self.tunnel_pid_file)
        env["FAKE_TUNNEL_CHILD_PID_FILE"] = str(self.tunnel_child_pid_file)
        return env

    def start_publisher(self, directory_port, token):
        self.write_file("registrar.key", REGISTRAR_KEY + "\n")
        bin_dir = self.write_fake_cloudflared()
        used = set()
        self.registrar_dns_port = reserve_port(used, require_udp=True)
        self.registrar_api_port = reserve_port(used)
        config = {
            "directoryUrl": f"http://127.0.0.1:{directory_port}",
            "gadgetId": GADGET,
            "registrar": {
                "hostname": REGISTRAR_HOST,
                "dnsListen": f"127.0.0.1:{self.registrar_dns_port}",
                "apiListen": f"127.0.0.1:{self.registrar_api_port}",
                "apiKeyFile": "registrar.key",
            },
            "services": [
                {
                    "name": DIRECTORY_NAME,
                    "localPort": self.origin_port,
                    "provider": "cloudflare-quick",
                    "onDemand": True,
                }
            ],
        }
        config_path = self.write_file("publisher.json", json.dumps(config) + "\n")
        self.publisher = self.spawn(
            "publish",
            [self.args.agent_binary, "--config", str(config_path)],
            self.publisher_env(token, bin_dir),
            self.publisher_out,
            self.publisher_err,
        )
        self.wait_condition(
            "publish",
            "publisher registrar did not start",
            lambda: "registrar listening" in read_text(self.publisher_out),
            processes=(self.publisher,),
            logs=self.publisher_logs,
        )
        self.wait_condition(
            "publish",
            "publisher on-demand service was not admitted",
            lambda: f"admitted service={DIRECTORY_NAME} generation=1" in read_text(self.publisher_out),
            processes=(self.publisher,),
            logs=self.publisher_logs,
        )
        require(
            not self.tunnel_pid_file.exists(),
            "publish",
            "fake tunnel started before a resolve requested a lease",
        )

    def verify_registrar_interception(self):
        rcode, addresses = exchange_dns(self.registrar_dns_port, 0x4101, REGISTRAR_HOST)
        require(
            rcode == 0 and addresses == ["127.0.0.1"],
            "publish",
            f"registrar DNS answer rcode={rcode} addresses={addresses}, want A 127.0.0.1",
        )
        unrelated_rcode, unrelated_addresses = exchange_dns(
            self.registrar_dns_port, 0x4102, "unrelated.example"
        )
        require(
            unrelated_rcode == 5 and not unrelated_addresses,
            "publish",
            f"unrelated DNS answer rcode={unrelated_rcode} addresses={unrelated_addresses}, want REFUSED",
        )
        print(f"PASS stage=publish dns={REGISTRAR_HOST} answer=127.0.0.1")

    def register_name(self):
        body = json.dumps(
            {"name": DIRECTORY_NAME, "origin": f"127.0.0.1:{self.origin_port}"},
            separators=(",", ":"),
        ).encode("utf-8")
        status, _, response_body = http_request(
            self.registrar_api_port,
            "POST",
            "/api/register",
            headers={
                "Host": f"{REGISTRAR_HOST}:{self.registrar_api_port}",
                "Authorization": "Bearer " + REGISTRAR_KEY,
                "Content-Type": "application/json",
            },
            body=body,
        )
        require(
            status == 201,
            "publish",
            f"registrar register returned HTTP {status}: {redact(response_body.decode('utf-8', 'replace'), self.secrets)}",
        )
        declaration = json.loads(response_body.decode("utf-8"))
        require(
            declaration.get("name") == DIRECTORY_NAME
            and declaration.get("origin") == f"127.0.0.1:{self.origin_port}"
            and declaration.get("generation") == 1
            and isinstance(declaration.get("expiresAt"), int)
            and declaration["expiresAt"] > int(time.time() * 1000),
            "publish",
            f"unexpected registrar declaration: {declaration}",
        )
        print(
            f"PASS stage=publish name={DIRECTORY_NAME} generation=1 origin=127.0.0.1:{self.origin_port}"
        )

    def directory_export(self, token):
        status, _, body = http_request(
            self.args.directory_port,
            "GET",
            "/_admin/export",
            headers={"Authorization": "Bearer " + token},
            timeout=DEFAULT_TIMEOUT,
        )
        require(status == 200, "directory", f"admin export returned HTTP {status}")
        return json.loads(body.decode("utf-8"))

    def assert_no_endpoint_lease(self, token, stage):
        exported = self.directory_export(token)
        require(
            exported.get("endpoints") == [],
            stage,
            f"directory persisted an endpoint lease: {exported.get('endpoints')}",
        )

    def fixture_state(self):
        status, _, body = http_request(
            self.args.directory_port, "GET", "/_verify/state", timeout=DEFAULT_TIMEOUT
        )
        require(status == 200, "resolve", f"fixture state returned HTTP {status}")
        return json.loads(body.decode("utf-8"))

    def start_resolver(self, directory_port, token):
        resolver_port = reserve_port(set())
        config = {
            "directoryUrl": f"http://127.0.0.1:{directory_port}",
            "gadgetId": RESOLVER_GADGET,
            "resolver": {
                "listen": f"127.0.0.1:{resolver_port}",
                "suffix": "dir",
                "upstream": "127.0.0.1:9",
                "answer": "127.0.0.1",
            },
        }
        config_path = self.write_file("resolver.json", json.dumps(config) + "\n")
        env = self.env.copy()
        env["PHONE_ROUTER_AGENT_TOKEN"] = token
        self.resolver = self.spawn(
            "resolver",
            [self.args.agent_binary, "--config", str(config_path), "resolver"],
            env,
            self.resolver_out,
            self.resolver_err,
        )
        self.wait_condition(
            "resolver",
            "resolver did not start listening",
            lambda: "resolver listening" in read_text(self.resolver_out),
            processes=(self.resolver,),
            logs=self.resolver_logs,
        )
        return resolver_port

    def start_local_proxy(self, directory_port, token):
        proxy_port = reserve_port(set())
        config = {
            "directoryUrl": f"http://127.0.0.1:{directory_port}",
            "gadgetId": RESOLVER_GADGET,
            "services": [
                {
                    "name": LOCAL_SERVICE,
                    "localPort": self.origin_port,
                    "provider": "cloudflare-quick",
                }
            ],
        }
        config_path = self.write_file("local-proxy.json", json.dumps(config) + "\n")
        env = self.env.copy()
        env["PHONE_ROUTER_AGENT_TOKEN"] = token
        self.local_proxy = self.spawn(
            "connect",
            [
                self.args.agent_binary,
                "--config",
                str(config_path),
                "local-proxy",
                "--listen",
                f"127.0.0.1:{proxy_port}",
                "--suffix",
                LOCAL_PROXY_SUFFIX,
            ],
            env,
            self.proxy_out,
            self.proxy_err,
        )
        self.wait_condition(
            "connect",
            "local-proxy did not start listening",
            lambda: "local-proxy: listening on" in read_text(self.proxy_out),
            processes=(self.local_proxy,),
            logs=self.proxy_logs,
        )
        return proxy_port

    def resolve_name(self, resolver_port):
        rcode, addresses = exchange_dns(resolver_port, 0x4201, DIRECTORY_NAME, timeout=DEFAULT_TIMEOUT)
        require(
            rcode == 0 and addresses == ["127.0.0.1"],
            "resolve",
            f"resolver DNS answer rcode={rcode} addresses={addresses}, want A 127.0.0.1",
        )
        self.wait_condition(
            "resolve",
            "publisher fake tunnel did not launch for on-demand lease",
            lambda: self.tunnel_pid_file.exists() and self.tunnel_pid_file.stat().st_size > 0,
            processes=(self.publisher,),
            logs=self.publisher_logs,
        )
        tunnel_pid = read_pid(self.tunnel_pid_file)
        require(process_alive(tunnel_pid), "resolve", "fake tunnel process is not alive")
        state = self.fixture_state()
        require(
            state.get("originalEndpoint") == TUNNEL_ENDPOINT and state.get("rewrites", 0) >= 1,
            "resolve",
            f"fixture did not relay publisher lease {TUNNEL_ENDPOINT}: {state}",
        )
        print(
            f"PASS stage=resolve name={DIRECTORY_NAME} answer=127.0.0.1 lease={TUNNEL_ENDPOINT} generation=1"
        )

    def connect_through_proxy(self, proxy_port):
        status, _, body = http_request(
            proxy_port,
            "GET",
            CLIENT_PATH,
            headers={"Host": DIRECTORY_NAME, "Connection": "close"},
            timeout=DEFAULT_TIMEOUT,
        )
        require(
            status == 200 and body == ORIGIN_BODY,
            "connect",
            f"local-proxy response status={status} body={body!r}",
        )
        requests = [
            (method, path, host)
            for method, path, host in self.origin.snapshot()
            if method == "GET" and path == CLIENT_PATH
        ]
        require(
            requests and requests[-1] == ("GET", CLIENT_PATH, DIRECTORY_NAME),
            "connect",
            f"origin did not receive forwarded request with Host {DIRECTORY_NAME}: {self.origin.snapshot()}",
        )
        print(
            f"PASS stage=connect host={DIRECTORY_NAME} path={CLIENT_PATH} body={ORIGIN_BODY.decode().strip()}"
        )

    def delete_name(self, token):
        body = json.dumps({"name": DIRECTORY_NAME}, separators=(",", ":")).encode("utf-8")
        status, _, response_body = http_request(
            self.registrar_api_port,
            "POST",
            "/api/delete",
            headers={
                "Host": f"{REGISTRAR_HOST}:{self.registrar_api_port}",
                "Authorization": "Bearer " + REGISTRAR_KEY,
                "Content-Type": "application/json",
            },
            body=body,
        )
        require(
            status == 200 and json.loads(response_body.decode("utf-8")).get("deleted") is True,
            "cleanup",
            f"registrar delete returned HTTP {status}: {redact(response_body.decode('utf-8', 'replace'), self.secrets)}",
        )
        resolve_status, _, _ = http_request(
            self.args.directory_port,
            "GET",
            f"/_resolve/{DIRECTORY_NAME}",
            headers={"Authorization": "Bearer " + token},
        )
        require(
            resolve_status == 404,
            "cleanup",
            f"directory still resolved deleted name: HTTP {resolve_status}",
        )

    def stop_publisher_and_verify_tunnel(self):
        tunnel_pid = read_pid(self.tunnel_pid_file)
        child_pid = read_pid(self.tunnel_child_pid_file)
        stop_process(self.publisher)
        self.wait_condition(
            "cleanup",
            "publisher shutdown did not stop the fake tunnel process tree",
            lambda: not process_alive(tunnel_pid) and not process_alive(child_pid),
            timeout=4.0,
        )
        print(f"PASS stage=cleanup deleted=true tunnelPid={tunnel_pid} stopped=true")

    def run(self):
        self.origin_thread.start()
        directory_port, token = self.start_fixture()
        self.args.directory_port = directory_port
        self.start_publisher(directory_port, token)
        self.verify_registrar_interception()
        self.register_name()
        self.assert_no_endpoint_lease(token, "publish")
        resolver_port = self.start_resolver(directory_port, token)
        proxy_port = self.start_local_proxy(directory_port, token)
        self.resolve_name(resolver_port)
        self.assert_no_endpoint_lease(token, "resolve")
        self.connect_through_proxy(proxy_port)
        self.assert_no_endpoint_lease(token, "connect")
        self.delete_name(token)
        self.stop_publisher_and_verify_tunnel()

    def cleanup(self):
        for process in reversed(self.processes):
            stop_process(process)
        for pid_path in (self.tunnel_pid_file, self.tunnel_child_pid_file):
            pid = read_pid(pid_path)
            if process_alive(pid):
                try:
                    os.kill(pid, signal.SIGKILL)
                except OSError:
                    pass
        try:
            self.origin.shutdown()
            self.origin.server_close()
        except OSError:
            pass


def parse_args():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--classpath", required=True)
    parser.add_argument("--fixture-class", required=True)
    parser.add_argument("--agent-binary", required=True)
    parser.add_argument("--work-dir", required=True)
    return parser.parse_args()


def main():
    sys.stdout.reconfigure(line_buffering=True)
    args = parse_args()
    run = SmokeRun(args)
    try:
        run.run()
    except SmokeError as error:
        print(
            f"FAIL verify-publish-resolve-connect: {error.stage}: {error.reason}",
            file=sys.stderr,
        )
        return 1
    except Exception as error:
        print(
            f"FAIL verify-publish-resolve-connect: unexpected: {type(error).__name__}: {error}",
            file=sys.stderr,
        )
        return 1
    finally:
        run.cleanup()
    print("PASS verify-publish-resolve-connect")
    return 0


if __name__ == "__main__":
    sys.exit(main())
