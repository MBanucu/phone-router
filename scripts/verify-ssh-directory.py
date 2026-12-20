#!/usr/bin/env python3
"""Drive live SSH-through-directory verification on loopback.

The verifier publishes ssh.dir through the virtual registrar and /_publish,
registers Pinggy TCP endpoint leases from the real Go agent, resolves and
rotates the lease through the real Java directory fixture, and pipes OpenSSH
through ssh-proxy and pinned host keys to a throwaway temporary sshd. It never
starts, stops or reconfigures a real phone sshd.
"""
import argparse
import hashlib
import http.client
import json
import os
import select
import shutil
import signal
import socket
import subprocess
import sys
import threading
import time
from pathlib import Path

SERVICE = "ssh.dir"
LEGACY_SERVICE = "ssh-termux"
REGISTRAR_HOST = "domain-register.dir"
REGISTRAR_KEY = "verify-ssh-directory-registrar-key"
GADGET = "publisher-ssh"
POLL_SECONDS = 0.05
DEFAULT_TIMEOUT = 12.0
PROCESS_STOP_TIMEOUT = 3.0
DIAL_TIMEOUT = 2.0
FORWARDER_COUNT = 8
REAL_SSHD_PORT = 8022


class VerifyError(Exception):
    def __init__(self, stage, reason):
        super().__init__(f"{stage}: {reason}")
        self.stage = stage
        self.reason = reason


def require(condition, stage, reason):
    if not condition:
        raise VerifyError(stage, reason)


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
        process.wait(timeout=DIAL_TIMEOUT)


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


def file_sha256(path):
    digest = hashlib.sha256()
    digest.update(Path(path).read_bytes())
    return digest.hexdigest()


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
    raise VerifyError("setup", "could not reserve a free loopback port")


def http_request(port, method, path, headers=None, body=None, timeout=DEFAULT_TIMEOUT):
    connection = http.client.HTTPConnection("127.0.0.1", port, timeout=timeout)
    try:
        connection.request(method, path, body=body, headers=headers or {})
        response = connection.getresponse()
        data = response.read()
        return response.status, {k.lower(): v for k, v in response.getheaders()}, data
    except OSError as error:
        raise VerifyError("http", f"{method} {path}: {error}") from error
    finally:
        connection.close()


def wait_port(port, processes=(), timeout=DEFAULT_TIMEOUT):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        for process in processes:
            if process.poll() is not None:
                return False
        probe = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        try:
            if probe.connect_ex(("127.0.0.1", port)) == 0:
                return True
        finally:
            probe.close()
        time.sleep(POLL_SECONDS)
    return False


def read_until(stream, expected, timeout=DEFAULT_TIMEOUT):
    data = b""
    deadline = time.monotonic() + timeout
    while expected not in data:
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            break
        ready, _, _ = select.select([stream], [], [], min(remaining, POLL_SECONDS))
        if not ready:
            continue
        chunk = os.read(stream.fileno(), 4096)
        if not chunk:
            break
        data += chunk
    return data


class Forwarder:
    """Loopback TCP forwarder that logs each accepted connection."""

    def __init__(self, target_port, log_path):
        self.target_port = target_port
        self.log_path = log_path
        Path(log_path).write_text("", encoding="utf-8")
        self.listener = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        self.listener.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        self.listener.bind(("127.0.0.1", 0))
        self.listener.listen()
        self.port = self.listener.getsockname()[1]
        self.stop_event = threading.Event()
        self.connections = []
        self.lock = threading.Lock()
        self.thread = threading.Thread(target=self._serve, daemon=True)

    def start(self):
        self.thread.start()

    def _serve(self):
        self.listener.settimeout(POLL_SECONDS)
        while not self.stop_event.is_set():
            try:
                client, _ = self.listener.accept()
            except socket.timeout:
                continue
            except OSError:
                break
            with self.log_path.open("a", encoding="utf-8") as handle:
                handle.write("accept\n")
            threading.Thread(target=self._handle, args=(client,), daemon=True).start()

    def _handle(self, client):
        try:
            upstream = socket.create_connection(
                ("127.0.0.1", self.target_port), timeout=DIAL_TIMEOUT
            )
        except OSError:
            client.close()
            return
        with self.lock:
            self.connections.extend([client, upstream])

        def pump(source, destination):
            try:
                while not self.stop_event.is_set():
                    data = source.recv(4096)
                    if not data:
                        break
                    destination.sendall(data)
            except OSError:
                pass
            finally:
                try:
                    destination.shutdown(socket.SHUT_WR)
                except OSError:
                    pass

        first = threading.Thread(target=pump, args=(client, upstream), daemon=True)
        first.start()
        pump(upstream, client)
        first.join(timeout=DIAL_TIMEOUT)
        for connection in (client, upstream):
            try:
                connection.close()
            except OSError:
                pass

    def accept_count(self):
        try:
            return sum(
                1
                for line in self.log_path.read_text(encoding="utf-8").splitlines()
                if line == "accept"
            )
        except OSError:
            return 0

    def close(self):
        self.stop_event.set()
        try:
            self.listener.close()
        except OSError:
            pass
        with self.lock:
            for connection in self.connections:
                try:
                    connection.close()
                except OSError:
                    pass


class EchoServer:
    """Loopback TCP echo server used when sshd/ssh are unavailable."""

    def __init__(self):
        self.listener = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        self.listener.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        self.listener.bind(("127.0.0.1", 0))
        self.listener.listen()
        self.port = self.listener.getsockname()[1]
        self.stop_event = threading.Event()
        self.thread = threading.Thread(target=self._serve, daemon=True)

    def start(self):
        self.thread.start()

    def _serve(self):
        self.listener.settimeout(POLL_SECONDS)
        while not self.stop_event.is_set():
            try:
                connection, _ = self.listener.accept()
            except socket.timeout:
                continue
            except OSError:
                break
            threading.Thread(target=self._handle, args=(connection,), daemon=True).start()

    def _handle(self, connection):
        try:
            while not self.stop_event.is_set():
                data = connection.recv(4096)
                if not data:
                    break
                connection.sendall(data)
        except OSError:
            pass
        finally:
            try:
                connection.close()
            except OSError:
                pass

    def close(self):
        self.stop_event.set()
        try:
            self.listener.close()
        except OSError:
            pass


class VerifyRun:
    def __init__(self, args):
        self.args = args
        self.work = Path(args.work_dir)
        self.map_dir = self.work / "map"
        self.bin_dir = self.work / "bin"
        self.home_dir = self.work / "home"
        self.forwarder_dir = self.work / "forwarders"
        for directory in (self.map_dir, self.bin_dir, self.home_dir, self.forwarder_dir):
            directory.mkdir(parents=True, exist_ok=True)
        self.env = os.environ.copy()
        self.secrets = [REGISTRAR_KEY]
        self.processes = []
        self.forwarders = {}
        self.echo_server = None
        self.sshd_process = None
        self.sshd_state = None
        self.sshd_binary = shutil.which("sshd")
        self.ssh_binary = shutil.which("ssh")
        self.keygen_binary = shutil.which("ssh-keygen")
        self.publisher_config = self.work / "publisher.json"
        self.fixture_out = self.work / "fixture.out"
        self.fixture_err = self.work / "fixture.err"
        self.fixture_logs = (self.fixture_out, self.fixture_err)
        self.publisher_out = self.work / "publisher.out"
        self.publisher_err = self.work / "publisher.err"
        self.publisher_logs = (self.publisher_out, self.publisher_err)

    def wait_condition(
        self, stage, description, predicate, timeout=DEFAULT_TIMEOUT, processes=(), logs=()
    ):
        deadline = time.monotonic() + timeout
        last_error = None
        while time.monotonic() < deadline:
            for process in processes:
                if process.poll() is not None:
                    raise VerifyError(
                        stage,
                        f"{description}: process exited {process.returncode}"
                        + self.logs_suffix(logs),
                    )
            try:
                result = predicate()
                if result:
                    return result
            except VerifyError:
                raise
            except Exception as error:
                last_error = error
            time.sleep(POLL_SECONDS)
        detail = description
        if last_error is not None:
            detail += f" ({type(last_error).__name__}: {last_error})"
        raise VerifyError(stage, detail + self.logs_suffix(logs))

    def logs_suffix(self, logs):
        details = log_tails(logs, self.secrets)
        return f" [{details}]" if details else ""

    def spawn(self, stage, args, env, stdout_path, stderr_path):
        try:
            with Path(stdout_path).open("wb") as stdout, Path(stderr_path).open(
                "wb"
            ) as stderr:
                process = subprocess.Popen(args, env=env, stdout=stdout, stderr=stderr)
        except OSError as error:
            raise VerifyError(stage, f"start {args[0]}: {error}") from error
        self.processes.append(process)
        return process

    def write_file(self, path, content, mode=0o600):
        path = Path(path)
        path.write_text(content, encoding="utf-8")
        path.chmod(mode)
        return path

    def setup_target(self):
        if self.sshd_binary and self.ssh_binary and self.keygen_binary:
            if self.start_temp_sshd():
                return
            print("note: throwaway sshd did not start; using TCP echo fallback", file=sys.stderr)
        else:
            print(
                "note: sshd/ssh/ssh-keygen unavailable; using TCP echo fallback",
                file=sys.stderr,
            )
        self.echo_server = EchoServer()
        self.echo_server.start()
        self.target_port = self.echo_server.port
        self.mode = "echo"

    def start_temp_sshd(self):
        sshd_dir = self.work / "sshd"
        sshd_dir.mkdir(parents=True, exist_ok=True)
        host_key = sshd_dir / "host_key"
        client_key = sshd_dir / "client_key"
        authorized_keys = sshd_dir / "authorized_keys"
        for command in (
            [self.keygen_binary, "-q", "-t", "ed25519", "-N", "", "-C", "host@verify", "-f", str(host_key)],
            [
                self.keygen_binary,
                "-q",
                "-t",
                "ed25519",
                "-N",
                "",
                "-C",
                "client@verify",
                "-f",
                str(client_key),
            ],
        ):
            result = subprocess.run(command, capture_output=True, text=True)
            if result.returncode != 0:
                return False
        authorized_keys.write_bytes(Path(f"{client_key}.pub").read_bytes())
        authorized_keys.chmod(0o600)
        port = reserve_port({REAL_SSHD_PORT})
        config = sshd_dir / "sshd_config"
        config.write_text(
            f"""Port {port}
ListenAddress 127.0.0.1
HostKey {host_key}
PidFile {sshd_dir / "sshd.pid"}
AuthorizedKeysFile {authorized_keys}
PubkeyAuthentication yes
PasswordAuthentication no
KbdInteractiveAuthentication no
PermitEmptyPasswords no
StrictModes no
LogLevel ERROR
AllowTcpForwarding no
""",
            encoding="utf-8",
        )
        log_path = sshd_dir / "sshd.log"
        with log_path.open("wb") as log:
            process = subprocess.Popen(
                [self.sshd_binary, "-D", "-e", "-f", str(config)],
                stdout=log,
                stderr=log,
            )
        self.processes.append(process)
        if not wait_port(port, processes=(process,), timeout=5.0):
            print("dummy sshd log:", read_text(log_path), file=sys.stderr)
            stop_process(process)
            self.processes.remove(process)
            return False
        self.sshd_process = process
        self.sshd_dir = sshd_dir
        self.host_key = host_key
        self.client_key = client_key
        self.sshd_config = config
        self.sshd_port = port
        self.target_port = port
        self.mode = "sshd"
        self.sshd_state = self.snapshot_sshd()
        return True

    def snapshot_sshd(self):
        return {
            "pid": self.sshd_process.pid,
            "alive": process_alive(self.sshd_process.pid),
            "config_sha256": file_sha256(self.sshd_config),
            "host_key_sha256": file_sha256(self.host_key),
        }

    def start_forwarders(self):
        for index in range(FORWARDER_COUNT):
            log_path = self.forwarder_dir / f"forwarder-{index}.log"
            forwarder = Forwarder(self.target_port, log_path)
            forwarder.start()
            self.forwarders[forwarder.port] = forwarder

    def write_fake_tunnel_ssh(self):
        ports = sorted(self.forwarders)
        python_script = self.bin_dir / "fake-tunnel-ssh.py"
        python_script.write_text(
            f"""import fcntl
import os
import pathlib
import signal

counter = pathlib.Path({str(self.work / "tunnel-count")!r})
lock_path = pathlib.Path({str(self.work / "tunnel-count.lock")!r})
map_dir = pathlib.Path({str(self.map_dir)!r})
ports = {ports!r}

with lock_path.open("a") as lock:
    fcntl.flock(lock, fcntl.LOCK_EX)
    with counter.open("a+") as handle:
        handle.seek(0)
        text = handle.read().strip()
        number = int(text) + 1 if text else 1
        handle.seek(0)
        handle.truncate()
        handle.write(str(number))
        handle.flush()
    host = f"tcp-{{number}}.pinggy.link"
    port = ports[(number - 1) % len(ports)]
    temporary = map_dir / f".{{host}}.port.tmp"
    temporary.write_text(str(port) + "\\n", encoding="utf-8")
    os.replace(temporary, map_dir / f"{{host}}.port")
print(f"tcp://{{host}}:443", flush=True)
while True:
    signal.pause()
""",
            encoding="utf-8",
        )
        script = self.bin_dir / "ssh"
        script.write_text(
            f"#!/bin/sh\nexec python3 {python_script} \"$@\"\n",
            encoding="utf-8",
        )
        script.chmod(0o755)

    def start_fixture(self):
        process = self.spawn(
            "directory",
            [
                "java",
                "-cp",
                self.args.classpath,
                self.args.fixture_class,
                str(self.map_dir),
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
        self.secrets.append(token)
        self.directory_port = int(parts[1])
        self.token = token

    def write_publisher_config(self):
        self.write_file(
            self.work / "registrar.key", REGISTRAR_KEY + "\n"
        )
        self.write_file(self.work / "agent.token", self.token + "\n")
        used = set()
        self.registrar_dns_port = reserve_port(used, require_udp=True)
        self.registrar_api_port = reserve_port(used)
        config = {
            "directoryUrl": f"http://127.0.0.1:{self.directory_port}",
            "gadgetId": GADGET,
            "tokenFile": "agent.token",
            "registrar": {
                "hostname": REGISTRAR_HOST,
                "dnsListen": f"127.0.0.1:{self.registrar_dns_port}",
                "apiListen": f"127.0.0.1:{self.registrar_api_port}",
                "apiKeyFile": "registrar.key",
            },
            "services": [
                {
                    "name": SERVICE,
                    "localPort": self.target_port,
                    "provider": "pinggy",
                    "protocol": "tcp",
                    "publish": True,
                },
                {
                    "name": LEGACY_SERVICE,
                    "localPort": self.target_port,
                    "provider": "pinggy",
                    "protocol": "tcp",
                },
            ],
        }
        self.write_file(self.publisher_config, json.dumps(config) + "\n")

    def start_publisher(self):
        env = self.env.copy()
        env["PATH"] = str(self.bin_dir) + os.pathsep + env.get("PATH", "")
        env["HOME"] = str(self.home_dir)
        env["PHONE_ROUTER_AGENT_TOKEN"] = self.token
        self.publisher = self.spawn(
            "publish",
            [self.args.agent_binary, "--config", str(self.publisher_config)],
            env,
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
            "publisher did not declare ssh.dir through /_publish",
            lambda: f"published name={SERVICE} origin=127.0.0.1:{self.target_port} generation=1"
            in read_text(self.publisher_out),
            processes=(self.publisher,),
            logs=self.publisher_logs,
        )

    def published_names(self):
        status, _, body = http_request(
            self.directory_port, "GET", "/_verify/published", timeout=DEFAULT_TIMEOUT
        )
        require(status == 200, "publish", f"published names returned HTTP {status}")
        return json.loads(body.decode("utf-8"))

    def directory_export(self):
        status, _, body = http_request(
            self.directory_port,
            "GET",
            "/_admin/export",
            headers={"Authorization": "Bearer " + self.token},
            timeout=DEFAULT_TIMEOUT,
        )
        require(status == 200, "directory", f"admin export returned HTTP {status}")
        return json.loads(body.decode("utf-8"))

    def endpoint_for(self, service):
        for endpoint in self.directory_export().get("endpoints", []):
            if endpoint.get("service") == service:
                return endpoint
        return None

    def mapped_port(self, endpoint_host):
        path = self.map_dir / f"{endpoint_host}.port"
        deadline = time.monotonic() + DEFAULT_TIMEOUT
        while time.monotonic() < deadline:
            if path.is_file():
                return int(path.read_text(encoding="utf-8").strip())
            time.sleep(POLL_SECONDS)
        raise VerifyError("lease", f"missing fake tunnel mapping for {endpoint_host}")

    def endpoint_host(self, endpoint):
        authority = endpoint[len("tcp://") :]
        return authority[: authority.rfind(":")]

    def verify_published(self):
        names = self.published_names()
        require(
            len(names) == 1
            and names[0].get("name") == SERVICE
            and names[0].get("origin") == f"127.0.0.1:{self.target_port}"
            and names[0].get("gadget") == GADGET
            and names[0].get("generation") == 1
            and names[0].get("expiresAt", 0) > int(time.time() * 1000),
            "publish",
            f"unexpected published names: {names}",
        )
        print(
            f"PASS stage=publish name={SERVICE} origin=127.0.0.1:{self.target_port} generation=1"
        )

    def wait_endpoints(self):
        def ready():
            endpoints = self.directory_export().get("endpoints", [])
            by_service = {endpoint.get("service"): endpoint for endpoint in endpoints}
            return (
                by_service.get(SERVICE, {}).get("generation") == 1
                and by_service.get(LEGACY_SERVICE, {}).get("generation") == 1
                and set(by_service) == {SERVICE, LEGACY_SERVICE}
                and all(
                    str(by_service[service].get("endpoint", "")).startswith("tcp://")
                    for service in (SERVICE, LEGACY_SERVICE)
                )
            )

        self.wait_condition(
            "publish",
            "publisher did not register generation 1 tcp:// endpoints",
            ready,
            processes=(self.publisher,),
            logs=self.publisher_logs,
        )

    def resolve_lookup(self, service):
        status, _, body = http_request(
            self.directory_port,
            "GET",
            f"/_resolve/{service}",
            headers={"Authorization": "Bearer " + self.token},
            timeout=DEFAULT_TIMEOUT,
        )
        require(status == 200, "resolve", f"/_resolve/{service} returned HTTP {status}")
        lookup = json.loads(body.decode("utf-8"))
        require(
            lookup.get("service") == service,
            "resolve",
            f"lookup service {lookup.get('service')} != {service}",
        )
        candidates = lookup.get("candidates", [])
        require(
            len(candidates) == 1
            and candidates[0].get("kind") == "loopback"
            and candidates[0].get("address") == lookup.get("endpoint", "")[len("tcp://") :],
            "resolve",
            f"unexpected loopback-leased lookup: {lookup}",
        )
        return lookup

    def assert_resolve_lease(self, service, generation):
        endpoint = self.directory_export()
        stored = next(
            item for item in endpoint["endpoints"] if item.get("service") == service
        )
        require(
            stored.get("generation") == generation,
            "resolve",
            f"{service} stored generation {stored.get('generation')} != {generation}",
        )
        require(
            str(stored.get("endpoint", "")).startswith("tcp://")
            and stored.get("provider") == "pinggy",
            "resolve",
            f"{service} stored lease is not a pinggy tcp:// lease: {stored}",
        )
        mapped = self.mapped_port(self.endpoint_host(stored["endpoint"]))
        lookup = self.resolve_lookup(service)
        require(
            lookup.get("generation") == generation
            and lookup.get("endpoint") == f"tcp://127.0.0.1:{mapped}",
            "resolve",
            f"{service} lookup generation/endpoint mismatch: {lookup}",
        )
        print(
            f"PASS stage=resolve name={service} generation={generation} "
            f"lease={stored['endpoint']} mapped=127.0.0.1:{mapped}"
        )
        return stored, mapped

    def run_dns_check(self):
        sys.path.insert(0, str(Path(__file__).resolve().parent))
        import struct

        def encode_name(name):
            out = bytearray()
            for label in name.rstrip(".").split("."):
                encoded = label.encode("ascii")
                out.append(len(encoded))
                out.extend(encoded)
            out.append(0)
            return bytes(out)

        query = struct.pack("!HHHHHH", 0x5101, 0x0100, 1, 0, 0, 0)
        query += encode_name(REGISTRAR_HOST) + struct.pack("!HH", 1, 1)
        connection = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        connection.settimeout(DEFAULT_TIMEOUT)
        try:
            connection.sendto(query, ("127.0.0.1", self.registrar_dns_port))
            response, _ = connection.recvfrom(4096)
        except OSError as error:
            raise VerifyError("publish", f"registrar DNS lookup failed: {error}") from error
        finally:
            connection.close()
        flags = struct.unpack("!H", response[2:4])[0] & 0x000F
        require(flags == 0, "publish", f"registrar DNS rcode {flags}, want 0")
        require(
            response[-4:] == socket.inet_aton("127.0.0.1"),
            "publish",
            "registrar DNS did not answer 127.0.0.1",
        )
        print(f"PASS stage=registrar dns={REGISTRAR_HOST} answer=127.0.0.1")

    def write_known_hosts(self, name):
        public_pub = f"{self.host_key}.pub"
        result = subprocess.run(
            [self.keygen_binary, "-lf", public_pub],
            capture_output=True,
            text=True,
            check=True,
        )
        fingerprint = next(
            token for token in result.stdout.split() if token.startswith("SHA256:")
        )
        known_hosts = self.sshd_dir / name
        result = subprocess.run(
            [
                self.args.agent_binary,
                "ssh-hostkey",
                "pin",
                "--known-hosts",
                str(known_hosts),
                "--public-key",
                public_pub,
                "--fingerprint",
                fingerprint,
            ],
            capture_output=True,
            text=True,
        )
        require(
            result.returncode == 0,
            "sshd",
            f"ssh-hostkey pin failed: {result.stderr.strip()}",
        )
        return known_hosts, fingerprint

    def write_ssh_config(self, path, alias, service, known_hosts):
        Path(path).write_text(
            f"""Host {alias}
    HostName 127.0.0.1
    User {os.environ.get("USER", "root")}
    Port {self.sshd_port}
    ProxyCommand {self.args.agent_binary} --config {self.publisher_config} ssh-proxy {service}
    HostKeyAlias phone-router-ssh
    StrictHostKeyChecking yes
    UserKnownHostsFile {known_hosts}
    GlobalKnownHostsFile /dev/null
    BatchMode yes
    IdentitiesOnly yes
    IdentityFile {self.client_key}
""",
            encoding="utf-8",
        )
        Path(path).chmod(0o600)

    def start_ssh_session(self, alias, config_path, command, stdout_path, stderr_path):
        with Path(stdout_path).open("wb") as stdout, Path(stderr_path).open("wb") as stderr:
            process = subprocess.Popen(
                [self.ssh_binary, "-F", str(config_path), alias, command],
                stdin=subprocess.PIPE,
                stdout=stdout,
                stderr=stderr,
            )
        self.processes.append(process)
        return process

    def ensure_token_absent(self, stage, *paths):
        for path in paths:
            text = read_text(path)
            for secret in self.secrets:
                require(
                    secret not in text,
                    stage,
                    f"bearer token or registrar key leaked into {path}",
                )

    def rotate_ssh_dir(self):
        status, _, body = http_request(
            self.directory_port, "POST", "/_verify/rotate", timeout=DEFAULT_TIMEOUT
        )
        require(status == 200, "rotate", f"rotate returned HTTP {status}: {body!r}")
        payload = json.loads(body.decode("utf-8"))
        require(
            payload.get("route") == SERVICE and payload.get("agentOrdered") is True,
            "rotate",
            f"unexpected rotate response: {payload}",
        )
        return payload

    def run_sshd_connections(self, known_hosts):
        config_path = self.sshd_dir / "ssh_config"
        self.write_ssh_config(config_path, "ssh-dir", SERVICE, known_hosts)
        first_out = self.work / "conn1.out"
        first_err = self.work / "conn1.err"
        first = self.start_ssh_session(
            "ssh-dir",
            config_path,
            "sh -c 'echo CONN1_READY; cat; echo CONN1_DONE'",
            first_out,
            first_err,
        )
        self.wait_condition(
            "connect",
            "first SSH connection did not become ready",
            lambda: process_alive(first.pid) and "CONN1_READY" in read_text(first_out),
            processes=(first,),
            logs=(first_out, first_err),
        )
        require(
            first.returncode is None,
            "connect",
            "first SSH connection exited before rotation",
        )
        first_forwarder = self.forwarders[self.first_port]
        require(
            first_forwarder.accept_count() >= 1,
            "connect",
            "first SSH connection did not use generation 1 forwarder",
        )
        self.first_forwarder_accepts = first_forwarder.accept_count()
        stderr1 = read_text(first_err)
        require(
            f"ssh-proxy: service={SERVICE} chosen loopback 127.0.0.1:{self.first_port}"
            in stderr1,
            "connect",
            f"first ssh-proxy stderr missing chosen loopback lease: {stderr1}",
        )
        self.ensure_token_absent("connect", first_out, first_err)
        print(f"PASS stage=connect name={SERVICE} generation=1 host-key=pinned")

        self.rotate_ssh_dir()
        second = None
        second_out = self.work / "conn2.out"
        second_err = self.work / "conn2.err"
        try:
            self.wait_condition(
                "rotate",
                "directory did not publish ssh.dir generation 2",
                lambda: (self.endpoint_for(SERVICE) or {}).get("generation") == 2,
                processes=(self.publisher,),
                logs=self.publisher_logs,
            )
            second_endpoint = self.endpoint_for(SERVICE)
            require(
                second_endpoint.get("endpoint") != self.first_endpoint,
                "rotate",
                "generation 2 did not change the ssh.dir endpoint lease",
            )
            self.second_port = self.mapped_port(
                self.endpoint_host(second_endpoint["endpoint"])
            )
            require(
                self.second_port != self.first_port,
                "rotate",
                "generation 2 reused the generation 1 tunnel forwarder",
            )
            self.assert_resolve_lease(SERVICE, 2)
            second = self.start_ssh_session(
                "ssh-dir",
                config_path,
                "printf CONN2_OK",
                second_out,
                second_err,
            )
            second.stdin.close()
            self.wait_condition(
                "rotate",
                "new SSH connection did not complete after rotation",
                lambda: second.poll() is not None,
                processes=(self.publisher,),
                logs=(second_out, second_err),
            )
            require(
                second.returncode == 0 and read_text(second_out) == "CONN2_OK",
                "rotate",
                f"new SSH connection failed: rc={second.returncode} "
                f"out={read_text(second_out)!r} err={read_text(second_err)!r}",
            )
            require(
                self.forwarders[self.second_port].accept_count() >= 1,
                "rotate",
                "new SSH connection did not use the generation 2 forwarder",
            )
            self.ensure_token_absent("rotate", second_out, second_err)
            require(
                first.poll() is None,
                "rotate",
                "existing generation 1 SSH session closed during rotation",
            )
            require(
                self.forwarders[self.first_port].accept_count()
                == self.first_forwarder_accepts,
                "rotate",
                "generation 1 forwarder accepted a new connection after rotation",
            )
            first.stdin.close()
            first.wait(timeout=DEFAULT_TIMEOUT)
            require(
                first.returncode == 0
                and "CONN1_DONE" in read_text(first_out)
                and read_text(first_out).count("CONN1_READY") == 1,
                "rotate",
                f"generation 1 session did not drain cleanly: rc={first.returncode} "
                f"out={read_text(first_out)!r} err={read_text(first_err)!r}",
            )
            self.ensure_token_absent("rotate", first_out, first_err)
            print(
                f"PASS stage=rotate name={SERVICE} generation=2 "
                f"old-session=drained new-session=generation-2"
            )
        finally:
            if second is not None and second.poll() is None:
                stop_process(second)
            if first.poll() is None:
                stop_process(first)

    def run_echo_connections(self):
        env = self.env.copy()
        env["PHONE_ROUTER_AGENT_TOKEN"] = self.token

        def start_proxy(service, out_path, err_path):
            with Path(out_path).open("wb") as stdout, Path(err_path).open("wb") as stderr:
                process = subprocess.Popen(
                    [
                        self.args.agent_binary,
                        "--config",
                        str(self.publisher_config),
                        "ssh-proxy",
                        service,
                    ],
                    env=env,
                    stdin=subprocess.PIPE,
                    stdout=stdout,
                    stderr=stderr,
                )
            self.processes.append(process)
            return process

        first_out = self.work / "echo1.out"
        first_err = self.work / "echo1.err"
        first = start_proxy(SERVICE, first_out, first_err)
        try:
            first.stdin.write(b"CONN1_ECHO\n")
            first.stdin.flush()
            self.wait_condition(
                "connect",
                "echo through ssh-proxy did not round-trip",
                lambda: self.forwarders[self.first_port].accept_count() >= 1
                and b"CONN1_ECHO" in Path(first_out).read_bytes(),
                timeout=DEFAULT_TIMEOUT,
            )
            self.first_forwarder_accepts = self.forwarders[
                self.first_port
            ].accept_count()
            print(f"PASS stage=connect name={SERVICE} generation=1 mode=tcp-echo")
            self.rotate_ssh_dir()
            self.wait_condition(
                "rotate",
                "directory did not publish ssh.dir generation 2",
                lambda: (self.endpoint_for(SERVICE) or {}).get("generation") == 2,
                processes=(self.publisher,),
                logs=self.publisher_logs,
            )
            second_endpoint = self.endpoint_for(SERVICE)
            require(
                second_endpoint.get("endpoint") != self.first_endpoint,
                "rotate",
                "generation 2 did not change the ssh.dir endpoint lease",
            )
            self.second_port = self.mapped_port(
                self.endpoint_host(second_endpoint["endpoint"])
            )
            self.assert_resolve_lease(SERVICE, 2)
            second_out = self.work / "echo2.out"
            second_err = self.work / "echo2.err"
            second = start_proxy(SERVICE, second_out, second_err)
            try:
                second.stdin.write(b"CONN2_ECHO\n")
                second.stdin.flush()
                second.stdin.close()
                second.wait(timeout=DEFAULT_TIMEOUT)
                require(
                    second.returncode == 0
                    and b"CONN2_ECHO" in Path(second_out).read_bytes(),
                    "rotate",
                    f"generation 2 echo failed: rc={second.returncode} "
                    f"out={Path(second_out).read_bytes()!r}",
                )
            finally:
                if second.poll() is None:
                    stop_process(second)
            require(
                self.forwarders[self.second_port].accept_count() >= 1,
                "rotate",
                "generation 2 echo did not use the new forwarder",
            )
            require(
                first.poll() is None,
                "rotate",
                "existing generation 1 echo session closed during rotation: "
                f"rc={first.returncode} out={Path(first_out).read_bytes()!r} "
                f"err={Path(first_err).read_bytes()!r}",
            )
            require(
                self.forwarders[self.first_port].accept_count()
                == self.first_forwarder_accepts,
                "rotate",
                "generation 1 forwarder accepted a new connection after rotation",
            )
            first.stdin.close()
            first.wait(timeout=DEFAULT_TIMEOUT)
            self.ensure_token_absent("rotate", first_out, first_err, second_out, second_err)
            print(
                f"PASS stage=rotate name={SERVICE} generation=2 "
                f"old-session=drained new-session=generation-2"
            )
        finally:
            if first.poll() is None:
                stop_process(first)

    def run_wrong_pin_check(self, known_hosts):
        if self.mode != "sshd":
            print("note: skipped OpenSSH wrong-pin check; sshd/ssh unavailable", file=sys.stderr)
            return
        wrong_key = self.sshd_dir / "wrong_host_key"
        result = subprocess.run(
            [
                self.keygen_binary,
                "-q",
                "-t",
                "ed25519",
                "-N",
                "",
                "-C",
                "wrong@verify",
                "-f",
                str(wrong_key),
            ],
            capture_output=True,
            text=True,
        )
        require(result.returncode == 0, "wrong-pin", "could not generate wrong host key")
        wrong_pub = f"{wrong_key}.pub"
        result = subprocess.run(
            [self.keygen_binary, "-lf", wrong_pub], capture_output=True, text=True, check=True
        )
        wrong_fp = next(
            token for token in result.stdout.split() if token.startswith("SHA256:")
        )
        wrong_known = self.sshd_dir / "wrong_known_hosts"
        result = subprocess.run(
            [
                self.args.agent_binary,
                "ssh-hostkey",
                "pin",
                "--known-hosts",
                str(wrong_known),
                "--public-key",
                wrong_pub,
                "--fingerprint",
                wrong_fp,
            ],
            capture_output=True,
            text=True,
        )
        require(result.returncode == 0, "wrong-pin", "could not pin wrong host key")
        config_path = self.sshd_dir / "ssh_config"
        out = self.work / "wrong.out"
        err = self.work / "wrong.err"
        with out.open("wb") as stdout, err.open("wb") as stderr:
            result = subprocess.run(
                [
                    self.ssh_binary,
                    "-F",
                    str(config_path),
                    "-o",
                    f"UserKnownHostsFile={wrong_known}",
                    "ssh-dir",
                    "printf SHOULD_NOT_RUN",
                ],
                stdin=subprocess.DEVNULL,
                stdout=stdout,
                stderr=stderr,
            )
        require(result.returncode != 0, "wrong-pin", "wrong host key was accepted")
        require(
            "SHOULD_NOT_RUN" not in read_text(out),
            "wrong-pin",
            "wrong host key ran the remote command",
        )
        require(
            "Host key verification failed" in read_text(err),
            "wrong-pin",
            f"wrong host key did not fail closed: {read_text(err)}",
        )
        self.ensure_token_absent("wrong-pin", out, err)
        print("PASS stage=wrong-pin host-key=rejected")

    def run_legacy_check(self, known_hosts):
        self.assert_resolve_lease(LEGACY_SERVICE, 1)
        if self.mode == "sshd":
            config_path = self.sshd_dir / "ssh_config_legacy"
            self.write_ssh_config(config_path, "ssh-termux", LEGACY_SERVICE, known_hosts)
            out = self.work / "legacy.out"
            err = self.work / "legacy.err"
            with out.open("wb") as stdout, err.open("wb") as stderr:
                result = subprocess.run(
                    [
                        self.ssh_binary,
                        "-F",
                        str(config_path),
                        "ssh-termux",
                        "printf SSH_TERMUX_OK",
                    ],
                    stdin=subprocess.DEVNULL,
                    stdout=stdout,
                    stderr=stderr,
                    timeout=DEFAULT_TIMEOUT,
                )
            require(
                result.returncode == 0 and read_text(out) == "SSH_TERMUX_OK",
                "legacy",
                f"legacy ssh-termux failed: rc={result.returncode} "
                f"out={read_text(out)!r} err={read_text(err)!r}",
            )
            self.ensure_token_absent("legacy", out, err)
        else:
            env = self.env.copy()
            env["PHONE_ROUTER_AGENT_TOKEN"] = self.token
            result = subprocess.run(
                [
                    self.args.agent_binary,
                    "--config",
                    str(self.publisher_config),
                    "ssh-proxy",
                    LEGACY_SERVICE,
                ],
                input=b"LEGACY_ECHO\n",
                capture_output=True,
                env=env,
                timeout=DEFAULT_TIMEOUT,
            )
            require(
                result.returncode == 0 and b"LEGACY_ECHO" in result.stdout,
                "legacy",
                f"legacy ssh-termux echo failed: rc={result.returncode} "
                f"out={result.stdout!r} err={result.stderr!r}",
            )
            require(
                self.token.encode() not in result.stdout + result.stderr,
                "legacy",
                "legacy ssh-termux leaked the bearer token",
            )
        print(f"PASS stage=legacy name={LEGACY_SERVICE} available=true")

    def run_missing_service_check(self):
        env = self.env.copy()
        env["PHONE_ROUTER_AGENT_TOKEN"] = self.token
        result = subprocess.run(
            [
                self.args.agent_binary,
                "--config",
                str(self.publisher_config),
                "ssh-proxy",
                "missing.dir",
            ],
            input=b"must not flow\n",
            capture_output=True,
            env=env,
            timeout=DEFAULT_TIMEOUT,
        )
        require(
            result.returncode == 3 and not result.stdout,
            "fail-closed",
            f"missing name exit={result.returncode} stdout={result.stdout!r}",
        )
        require(
            self.token.encode() not in result.stdout + result.stderr
            and REGISTRAR_KEY.encode() not in result.stdout + result.stderr,
            "fail-closed",
            "missing name output leaked a secret",
        )
        print("PASS stage=fail-closed missing-name=exit-3")

    def verify_sshd_untouched(self):
        if self.mode != "sshd":
            print("note: skipped sshd-untouched check; throwaway sshd unavailable", file=sys.stderr)
            return
        after = self.snapshot_sshd()
        require(
            after == self.sshd_state and after["alive"],
            "sshd",
            f"throwaway sshd changed during verification: before={self.sshd_state} after={after}",
        )
        print(
            f"PASS stage=sshd-untouched pid={after['pid']} "
            "config-unchanged=true host-key-unchanged=true"
        )

    def run(self):
        self.setup_target()
        self.start_forwarders()
        self.write_fake_tunnel_ssh()
        self.start_fixture()
        self.write_publisher_config()
        self.start_publisher()
        self.run_dns_check()
        self.verify_published()
        self.wait_endpoints()
        first_endpoint, self.first_port = self.assert_resolve_lease(SERVICE, 1)
        self.first_endpoint = first_endpoint["endpoint"]
        self.first_forwarder_accepts = 0
        if self.mode == "sshd":
            known_hosts, fingerprint = self.write_known_hosts("known_hosts")
            print(
                f"PASS stage=host-key pin=phone-router-ssh fingerprint={fingerprint}"
            )
            self.run_sshd_connections(known_hosts)
            self.run_wrong_pin_check(known_hosts)
            self.run_legacy_check(known_hosts)
        else:
            self.run_echo_connections()
            self.run_wrong_pin_check(None)
            self.run_legacy_check(None)
        self.run_missing_service_check()
        self.verify_sshd_untouched()

    def cleanup(self):
        for process in reversed(self.processes):
            stop_process(process)
        for forwarder in self.forwarders.values():
            forwarder.close()
        if self.echo_server is not None:
            self.echo_server.close()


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
    run = VerifyRun(args)
    try:
        run.run()
    except VerifyError as error:
        print(
            f"FAIL verify-ssh-directory: {error.stage}: {error.reason}",
            file=sys.stderr,
        )
        return 1
    except Exception as error:
        print(
            f"FAIL verify-ssh-directory: unexpected: {type(error).__name__}: {error}",
            file=sys.stderr,
        )
        return 1
    finally:
        run.cleanup()
    print("PASS verify-ssh-directory")
    return 0


if __name__ == "__main__":
    sys.exit(main())
