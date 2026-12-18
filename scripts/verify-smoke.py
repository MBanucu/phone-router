#!/usr/bin/env python3
"""Drive the Epic 7 loopback smoke flow against the Java SmokeVerify directory fixture."""
import argparse
import json
import os
import signal
import subprocess
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path

SERVICE = "dummy"
GADGET = "laptop-agent"
FAKE_ENDPOINT = "https://smoke-tunnel.trycloudflare.com"
DEFAULT_TIMEOUT = 5.0
POLL_SECONDS = 0.05


class SmokeError(Exception):
    def __init__(self, stage, reason):
        super().__init__(f"{stage}: {reason}")
        self.stage = stage
        self.reason = reason


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


NO_REDIRECT = urllib.request.build_opener(NoRedirect)


def http_request(method, url, token, body=None, opener=None, timeout=2.0):
    headers = {}
    if token:
        headers["Authorization"] = "Bearer " + token
    data = None
    if body is not None:
        data = json.dumps(body).encode("utf-8")
        headers["Content-Type"] = "application/json"
    request = urllib.request.Request(url, data=data, method=method, headers=headers)
    client = opener or urllib.request.build_opener()
    try:
        with client.open(request, timeout=timeout) as response:
            return response.status, lower_headers(response.headers), response.read()
    except urllib.error.HTTPError as error:
        return error.code, lower_headers(error.headers), error.read()


def lower_headers(headers):
    return {key.lower(): value for key, value in headers.items()}


def state(base_url, token):
    status, _, body = http_request("GET", base_url + "/_verify/state", token)
    if status != 200:
        raise RuntimeError(f"state returned HTTP {status}")
    return json.loads(body.decode("utf-8"))


def resolve(base_url, token):
    status, _, body = http_request("GET", f"{base_url}/_resolve/{SERVICE}", token)
    if status != 200:
        raise RuntimeError(f"resolve returned HTTP {status}")
    return json.loads(body.decode("utf-8"))


def read_text(path):
    try:
        return path.read_text(encoding="utf-8", errors="replace")
    except OSError:
        return ""


def redact(text, token):
    return text.replace(token, "[REDACTED]") if token else text


def log_tails(paths, token):
    details = []
    for path in paths:
        text = redact(read_text(path), token)
        if text:
            tail = text[-1500:].strip()
            if tail:
                details.append(f"{path.name}: {tail}")
    return " | ".join(details)


def wait_stage(stage, description, predicate, token, timeout=DEFAULT_TIMEOUT, processes=(), logs=()):
    deadline = time.monotonic() + timeout
    last_error = None
    while time.monotonic() < deadline:
        for process in processes:
            if process.poll() is not None:
                raise SmokeError(
                    stage,
                    f"{description}: process exited {process.returncode}"
                    + suffix(log_tails(logs, token)),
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
    raise SmokeError(stage, detail + suffix(log_tails(logs, token)))


def suffix(details):
    return f" [{details}]" if details else ""


def start_process(args, env, stdout_path, stderr_path):
    with stdout_path.open("wb") as stdout, stderr_path.open("wb") as stderr:
        return subprocess.Popen(args, env=env, stdout=stdout, stderr=stderr)


def stop_process(process):
    if process is None or process.poll() is not None:
        return
    process.terminate()
    try:
        process.wait(timeout=3)
    except subprocess.TimeoutExpired:
        process.kill()
        process.wait(timeout=2)


def read_pid(path):
    try:
        value = path.read_text(encoding="utf-8").strip()
        return int(value) if value else None
    except (OSError, ValueError):
        return None


def pid_alive(pid):
    if not pid or pid <= 0:
        return False
    stat_path = Path(f"/proc/{pid}/stat")
    try:
        stat = stat_path.read_text(encoding="utf-8")
    except OSError:
        return False
    end = stat.rfind(")")
    if end < 0 or end + 2 >= len(stat):
        return False
    return stat[end + 2] not in ("Z", "X")


def stop_tunnel_leftovers(work_dir):
    for name in ("tunnel.pid", "tunnel-child.pid"):
        pid = read_pid(work_dir / name)
        if pid_alive(pid):
            try:
                os.kill(pid, signal.SIGKILL)
            except OSError:
                pass


class SmokeRun:
    def __init__(self, args):
        self.args = args
        self.work = Path(args.work_dir)
        self.processes = []
        self.config_path = self.work / "agent.json"
        self.cache_path = self.work / "cache.json"
        self.agent_out = self.work / "agent.out"
        self.agent_err = self.work / "agent.err"
        self.subscriber_out = self.work / "subscriber.out"
        self.subscriber_err = self.work / "subscriber.err"
        self.tunnel_pid = self.work / "tunnel.pid"
        self.tunnel_child_pid = self.work / "tunnel-child.pid"
        self.env = self.agent_env()

    def agent_env(self):
        env = os.environ.copy()
        env["PATH"] = self.args.fake_bin + os.pathsep + env.get("PATH", "")
        env["PHONE_ROUTER_AGENT_TOKEN"] = self.args.token
        env["FAKE_TUNNEL_PID_FILE"] = str(self.tunnel_pid)
        env["FAKE_TUNNEL_CHILD_PID_FILE"] = str(self.tunnel_child_pid)
        return env

    def write_config(self):
        document = {
            "directoryUrl": self.args.base_url,
            "gadgetId": GADGET,
            "services": [
                {
                    "name": SERVICE,
                    "localPort": self.args.dummy_port,
                    "provider": "cloudflare-quick",
                }
            ],
        }
        self.config_path.write_text(json.dumps(document) + "\n", encoding="utf-8")

    def spawn(self, args, stdout_path, stderr_path):
        process = start_process(args, self.env, stdout_path, stderr_path)
        self.processes.append(process)
        return process

    def start_agent(self):
        return self.spawn(
            [self.args.agent_binary, "--config", str(self.config_path)],
            self.agent_out,
            self.agent_err,
        )

    def start_subscriber(self):
        return self.spawn(
            [
                self.args.agent_binary,
                "--config",
                str(self.config_path),
                "daemon",
                "--cache",
                str(self.cache_path),
            ],
            self.subscriber_out,
            self.subscriber_err,
        )

    def verify_register(self, agent):
        def registered():
            lookup = resolve(self.args.base_url, self.args.token)
            return (
                lookup.get("generation") == 1
                and lookup.get("endpoint") == FAKE_ENDPOINT
                and lookup.get("service") == SERVICE
            )

        lookup = wait_stage(
            "register",
            "resolve did not return the agent's registered endpoint",
            registered,
            self.args.token,
            processes=(agent,),
            logs=(self.agent_out, self.agent_err),
        )
        wait_stage(
            "register",
            "agent did not log registration",
            lambda: f"registered service={SERVICE} endpoint={FAKE_ENDPOINT}" in read_text(self.agent_out),
            self.args.token,
            processes=(agent,),
            logs=(self.agent_out, self.agent_err),
        )
        wait_stage(
            "register",
            "fake tunnel process tree is not alive",
            lambda: pid_alive(read_pid(self.tunnel_pid))
            and pid_alive(read_pid(self.tunnel_child_pid)),
            self.args.token,
            processes=(agent,),
            logs=(self.agent_out, self.agent_err),
        )
        print(
            f"PASS stage=register service={SERVICE} generation=1 endpoint={FAKE_ENDPOINT} tunnel=alive"
        )
        return lookup

    def verify_redirect_before_rotate(self):
        status, headers, _ = http_request(
            "GET",
            self.args.base_url + "/dummy/hello?x=1",
            self.args.token,
            opener=NO_REDIRECT,
        )
        expected = FAKE_ENDPOINT + "/hello?x=1"
        location = headers.get("location")
        if status != 302 or location != expected:
            raise SmokeError(
                "redirect",
                f"expected 302 Location {expected}, got {status} Location {location}",
            )
        print(f"PASS stage=redirect status=302 location={location}")

    def verify_subscriber_snapshot(self, subscriber):
        def cache_has_initial():
            try:
                document = json.loads(self.cache_path.read_text(encoding="utf-8"))
            except (OSError, ValueError):
                return False
            entry = document.get("services", {}).get(SERVICE)
            return (
                isinstance(entry, dict)
                and entry.get("generation") == 1
                and entry.get("endpoint") == FAKE_ENDPOINT
            )

        wait_stage(
            "subscriber",
            "subscriber cache did not record the initial generation",
            cache_has_initial,
            self.args.token,
            processes=(subscriber,),
            logs=(self.subscriber_out, self.subscriber_err),
        )
        wait_stage(
            "subscriber",
            "directory fixture did not register the subscriber socket",
            lambda: state(self.args.base_url, self.args.token).get("subscribers", 0) >= 1,
            self.args.token,
            processes=(subscriber,),
            logs=(self.subscriber_out, self.subscriber_err),
        )
        wait_stage(
            "subscriber",
            "agent control socket was still connected after shutdown",
            lambda: state(self.args.base_url, self.args.token).get("agentConnected") is False,
            self.args.token,
            processes=(subscriber,),
            logs=(self.subscriber_out, self.subscriber_err),
        )
        print(
            f"PASS stage=subscriber generation=1 endpoint={FAKE_ENDPOINT} cache=written"
        )

    def force_rotate(self):
        status, _, body = http_request(
            "POST",
            self.args.base_url + "/_verify/rotate",
            self.args.token,
            body={
                "endpoint": self.args.dummy_url,
                "ackDeadlineMs": 5000,
                "drainGraceMs": 0,
            },
        )
        if status != 200:
            raise SmokeError(
                "rotate",
                f"rotation trigger returned HTTP {status}: {body.decode('utf-8', 'replace')}",
            )
        started = json.loads(body.decode("utf-8"))
        if started.get("generation") != 2 or started.get("endpoint") != self.args.dummy_url:
            raise SmokeError("rotate", f"unexpected rotation response: {started}")
        handover_id = started.get("handoverId")
        if not isinstance(handover_id, str) or not handover_id:
            raise SmokeError("rotate", "rotation response missing handoverId")
        print(
            f"PASS stage=rotate handoverId={handover_id} generation=2 endpoint={self.args.dummy_url}"
        )
        return handover_id

    def verify_ack(self, subscriber, handover_id):
        expected = f"ack service={SERVICE} handoverId={handover_id}"
        wait_stage(
            "ack",
            "subscriber daemon did not ACK the handover",
            lambda: expected in read_text(self.subscriber_out),
            self.args.token,
            processes=(subscriber,),
            logs=(self.subscriber_out, self.subscriber_err),
        )
        print(f"PASS stage=ack service={SERVICE} handoverId={handover_id}")

    def verify_retire(self, subscriber, handover_id):
        def retired_state():
            snapshot = state(self.args.base_url, self.args.token)
            if (
                snapshot.get("generation") != 2
                or snapshot.get("endpoint") != self.args.dummy_url
                or snapshot.get("fallback") not in ("", None)
            ):
                return None
            for retirement in snapshot.get("retirements", []):
                if (
                    retirement.get("handoverId") == handover_id
                    and retirement.get("oldGeneration") == 1
                    and retirement.get("newGeneration") == 2
                    and retirement.get("missingSubscribers") == []
                    and len(retirement.get("acknowledgements", [])) >= 1
                ):
                    return retirement
            return None

        wait_stage(
            "retire",
            "old endpoint did not retire after subscriber ACK",
            retired_state,
            self.args.token,
            processes=(subscriber,),
            logs=(self.subscriber_out, self.subscriber_err),
        )

        def cache_fallback_cleared():
            try:
                document = json.loads(self.cache_path.read_text(encoding="utf-8"))
            except (OSError, ValueError):
                return False
            entry = document.get("services", {}).get(SERVICE)
            return (
                isinstance(entry, dict)
                and entry.get("generation") == 2
                and entry.get("endpoint") == self.args.dummy_url
                and not entry.get("fallback")
            )

        wait_stage(
            "retire",
            "subscriber cache kept the retired old endpoint as fallback",
            cache_fallback_cleared,
            self.args.token,
            processes=(subscriber,),
            logs=(self.subscriber_out, self.subscriber_err),
        )
        print(
            f"PASS stage=retire handoverId={handover_id} oldGeneration=1 missingSubscribers=0 fallback=cleared"
        )

    def verify_post_rotation(self):
        lookup = resolve(self.args.base_url, self.args.token)
        if (
            lookup.get("generation") != 2
            or lookup.get("endpoint") != self.args.dummy_url
            or lookup.get("fallback")
        ):
            raise SmokeError("resolve-after", f"unexpected post-rotation lookup: {lookup}")
        print(
            f"PASS stage=resolve-after generation=2 endpoint={self.args.dummy_url}"
        )

        status, headers, _ = http_request(
            "GET",
            self.args.base_url + "/dummy/index.html?via=smoke",
            self.args.token,
            opener=NO_REDIRECT,
        )
        expected = self.args.dummy_url + "/index.html?via=smoke"
        location = headers.get("location")
        if status != 302 or location != expected:
            raise SmokeError(
                "redirect-after",
                f"expected 302 Location {expected}, got {status} Location {location}",
            )
        followed_status, _, body = http_request("GET", location, self.args.token)
        marker = body.decode("utf-8", "replace").strip()
        if followed_status != 200 or marker != "smoke-dummy-ok":
            raise SmokeError(
                "redirect-after",
                f"following redirect got HTTP {followed_status} body {marker!r}",
            )
        print(
            f"PASS stage=redirect-after status=302 location={location} body=smoke-dummy-ok"
        )

    def run(self):
        self.write_config()
        agent = self.start_agent()
        self.verify_register(agent)
        self.verify_redirect_before_rotate()
        stop_process(agent)
        subscriber = self.start_subscriber()
        self.verify_subscriber_snapshot(subscriber)
        handover_id = self.force_rotate()
        self.verify_ack(subscriber, handover_id)
        self.verify_retire(subscriber, handover_id)
        self.verify_post_rotation()
        stop_process(subscriber)

    def cleanup(self):
        for process in reversed(self.processes):
            stop_process(process)
        stop_tunnel_leftovers(self.work)


def parse_args():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base-url", required=True)
    parser.add_argument("--token", required=True)
    parser.add_argument("--agent-binary", required=True)
    parser.add_argument("--fake-bin", required=True)
    parser.add_argument("--work-dir", required=True)
    parser.add_argument("--dummy-port", required=True, type=int)
    parser.add_argument("--dummy-url", required=True)
    return parser.parse_args()


def main():
    sys.stdout.reconfigure(line_buffering=True)
    args = parse_args()
    run = SmokeRun(args)
    try:
        run.run()
    except SmokeError as error:
        print(f"FAIL verify-smoke: {error.stage}: {error.reason}", file=sys.stderr)
        return 1
    except Exception as error:
        print(f"FAIL verify-smoke: unexpected: {type(error).__name__}: {error}", file=sys.stderr)
        return 1
    finally:
        run.cleanup()
    print("PASS verify-smoke")
    return 0


if __name__ == "__main__":
    sys.exit(main())
