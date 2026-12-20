#!/usr/bin/env python3
"""Check workflow action pinning, verifier sharding/exclusions and prebuilt classes."""
import re
import sys
from collections import Counter
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
USES = re.compile(r"^\s*(?:-\s+)?uses:\s*([^\s#]+)(?:\s*#.*)?$", re.MULTILINE)
PINNED = re.compile(r"^[^@\s]+@[0-9a-f]{40}$")
AUDITED_NODE24_ACTIONS = {
    "actions/checkout": "3d3c42e5aac5ba805825da76410c181273ba90b1",
    "actions/setup-java": "d1374f8ac74474200d16ef8ecee22c7ae7a51880",
    "actions/setup-go": "d8cbb8045d7f43706b9177cceb36c1f91a6644d5",
    "actions/cache": "55cc8345863c7cc4c66a329aec7e433d2d1c52a9",
    "actions/upload-artifact": "cf430e030ddbb5b0abf93d22962f4752f3646cd9",
    "actions/download-artifact": "9000827ccba6bdab643e8b6fd33ac0654aef8333",
    "dorny/paths-filter": "ceb8a2b8f2d89434be7ff52d3de7ec3738c5cc9d",
}

DETERMINISTIC = {
    "scripts/verify-agent-candidates.sh": "AgentCandidatesVerify",
    "scripts/verify-agent-client.sh": "AgentClientVerify",
    "scripts/verify-candidates.sh": "CandidatesVerify",
    "scripts/verify-command-channel.sh": "CommandChannelVerify",
    "scripts/verify-events-push.sh": "EventsPushVerify",
    "scripts/verify-failover.sh": "FailoverLiveVerify",
    "scripts/verify-handover.sh": "HandoverVerify",
    "scripts/verify-lan-forwarder.sh": "LanForwarderVerify",
    "scripts/verify-lan-directory.sh": "LanDirectoryVerify",
    "scripts/verify-mdns.sh": "MdnsAdvertisementVerify",
    "scripts/verify-reconnect.sh": "ReconnectVerify",
    "scripts/verify-rotation.sh": "RotationLiveVerify",
    "scripts/verify-publish-resolve-connect.sh": "PublishResolveConnectVerify",
    "scripts/verify-quic-build.sh": None,
    "scripts/verify-quic-live.sh": None,
    "scripts/verify-smoke.sh": "SmokeVerify",
    "scripts/verify-ssh-directory.sh": "SshDirectoryVerify",
    "scripts/verify-ssh-hostkey.sh": None,
    "scripts/verify-ssh-proxy.sh": None,
    "scripts/verify-supervised-mode.sh": "SupervisedModeVerify",
    "scripts/verify-coverage.sh": None,
    "scripts/verify-coverage-trend.sh": None,
    "scripts/verify-ngrok-agent.sh": None,
}
EXCLUDED_LIVE = {
    "scripts/verify-cloudflared.sh": "CloudflaredLiveVerify",
    "scripts/verify-ssh-runners.sh": "SshRunnersLiveVerify",
    "scripts/verify-supervisor.sh": "SupervisorLiveVerify",
    "scripts/verify-tailscale-serve.sh": "TailscaleServeLiveVerify",
    "scripts/verify-zrok.sh": None,
    "scripts/verify-events-sse.sh": None,
}


def fail(errors):
    for error in errors:
        print(f"FAIL: {error}", file=sys.stderr)
    raise SystemExit(1)


def active_lines(text):
    return "\n".join(
        line.split("#", 1)[0] for line in text.splitlines()
    )


def extract_job(text, name):
    lines = text.splitlines()
    start = None
    for index, line in enumerate(lines):
        if line == f"  {name}:":
            start = index + 1
            break
    if start is None:
        return None
    end = len(lines)
    for index in range(start, len(lines)):
        if re.match(r"^  [A-Za-z0-9_-]+:\s*$", lines[index]):
            end = index
            break
    return "\n".join(lines[start:end])


def check_action_pins(workflows, errors):
    for path in sorted(workflows.glob("*.yml")):
        text = path.read_text(encoding="utf-8")
        for match in USES.finditer(text):
            action = match.group(1)
            if action.startswith("./"):
                continue
            if not PINNED.match(action):
                errors.append(
                    f"{path.name}: action {action} must be pinned to a 40-char commit SHA"
                )
                continue
            name, sha = action.split("@", 1)
            audited = AUDITED_NODE24_ACTIONS.get(name)
            if audited is None:
                errors.append(
                    f"{path.name}: action {action} is not in the audited Node24 action pins"
                )
            elif sha != audited:
                errors.append(
                    f"{path.name}: action {name}@{sha} is not the audited Node24 pin {audited}"
                )


def check_verify_scripts(root, errors):
    deterministic_classes = {
        name for name in DETERMINISTIC.values() if name is not None
    }
    excluded_classes = {
        name for name in EXCLUDED_LIVE.values() if name is not None
    }
    verify_classes = {
        path.stem
        for path in (root / "test").rglob("*Verify.java")
    }
    unclassified = sorted(
        verify_classes - deterministic_classes - excluded_classes
    )
    for name in unclassified:
        errors.append(
            f"{name}.java is not wired into CI or explicitly listed as live-network-only"
        )
    for script, class_name in DETERMINISTIC.items():
        script_path = root / script
        if not script_path.is_file():
            errors.append(f"missing deterministic verify script: {script}")
            continue
        if class_name is not None and class_name not in script_path.read_text(encoding="utf-8"):
            errors.append(f"{script} does not run {class_name}")
    for script, class_name in EXCLUDED_LIVE.items():
        script_path = root / script
        if not script_path.is_file():
            errors.append(f"missing excluded verify script: {script}")
            continue
        if class_name is not None and class_name not in script_path.read_text(encoding="utf-8"):
            errors.append(f"{script} does not reference {class_name}")


def check_verify_shards(workflows, errors):
    build_path = workflows / "build.yml"
    if not build_path.is_file():
        errors.append("missing .github/workflows/build.yml")
        return
    verify_job = extract_job(build_path.read_text(encoding="utf-8"), "verify")
    if verify_job is None:
        errors.append("missing verify job in .github/workflows/build.yml")
        return
    wired = re.findall(
        r"^\s+(scripts/verify-[a-z0-9-]+\.sh)\s*$",
        active_lines(verify_job),
        re.MULTILINE,
    )
    counts = Counter(wired)
    for script in sorted(DETERMINISTIC):
        if counts[script] == 0:
            errors.append(
                f"deterministic verifier not assigned to a verify shard: {script}"
            )
        elif counts[script] > 1:
            errors.append(
                f"deterministic verifier appears in multiple verify shard entries: {script}"
            )
    for script in sorted(counts):
        if script not in DETERMINISTIC and script not in EXCLUDED_LIVE:
            errors.append(f"unknown script in verify shard matrix: {script}")

    comments = "\n".join(
        line for line in verify_job.splitlines() if line.lstrip().startswith("#")
    )
    for script in sorted(EXCLUDED_LIVE):
        if Path(script).name not in comments:
            errors.append(
                f"excluded verifier missing from explicit workflow exclusion comment: {script}"
            )
    for path in sorted(workflows.glob("*.yml")):
        active = active_lines(path.read_text(encoding="utf-8"))
        for script in sorted(EXCLUDED_LIVE):
            if script in active:
                errors.append(
                    f"live-network verifier must stay excluded from CI workflows: {script}"
                )

    if "matrix:" not in verify_job:
        errors.append("verify job must use a matrix of shards")
    if not re.search(r"SHARD_SCRIPTS:\s*\$\{\{\s*matrix\.scripts\s*\}\}", verify_job):
        errors.append("verify shard job must bind SHARD_SCRIPTS to matrix.scripts")
    if not re.search(r'\[ -n "\$SHARD_SCRIPTS" \]', verify_job):
        errors.append("verify shard runner must fail closed on an empty shard")
    if "set -euo pipefail" not in verify_job:
        errors.append("verify shard runner must use set -euo pipefail")


def check_shared_verify_classes(root, workflows, errors):
    build_path = workflows / "build.yml"
    if not build_path.is_file():
        return
    build_text = build_path.read_text(encoding="utf-8")
    compile_job = extract_job(build_text, "verify-classes")
    if compile_job is None:
        errors.append("missing verify-classes job that compiles core once")
    else:
        if "scripts/verify-compile-core.sh" not in compile_job:
            errors.append("verify-classes job must run scripts/verify-compile-core.sh")
        if "out/verify-classes" not in compile_job:
            errors.append("verify-classes job must compile into out/verify-classes")
        if (
            "actions/upload-artifact" not in compile_job
            or not re.search(r"name:\s*verify-classes\b", compile_job)
            or not re.search(r"path:\s*out/verify-classes\b", compile_job)
        ):
            errors.append(
                "verify-classes job must upload the verify-classes artifact from out/verify-classes"
            )
    verify_job = extract_job(build_text, "verify")
    if verify_job is None:
        return
    if not re.search(
        r"(?m)^\s*needs:\s*\[changes,\s*verify-classes\]\s*$", verify_job
    ):
        errors.append("verify job must depend on verify-classes")
    if "actions/download-artifact" not in verify_job:
        errors.append("verify job must download the verify-classes artifact")
    if (
        not re.search(r"name:\s*verify-classes\b", verify_job)
        or not re.search(r"path:\s*out/verify-classes\b", verify_job)
    ):
        errors.append(
            "verify job must download the verify-classes artifact into out/verify-classes"
        )
    if not re.search(
        r"PHONE_ROUTER_CORE_CLASSES:\s*\$\{\{\s*github\.workspace\s*\}\}/out/verify-classes",
        verify_job,
    ):
        errors.append(
            "verify job must set PHONE_ROUTER_CORE_CLASSES to the prebuilt classes dir"
        )

    helper = root / "scripts" / "verify-java.sh"
    if not helper.is_file():
        errors.append("missing shared scripts/verify-java.sh helper")
    compile_script = root / "scripts" / "verify-compile-core.sh"
    if not compile_script.is_file():
        errors.append("missing scripts/verify-compile-core.sh")
    for path in sorted((root / "scripts").glob("verify-*.sh")):
        if path.name == "verify-java.sh":
            continue
        active = "\n".join(
            line for line in path.read_text(encoding="utf-8").splitlines()
            if not line.lstrip().startswith("#")
        )
        if re.search(r"^\s*javac\s", active, re.MULTILINE):
            errors.append(
                f"{path.name} compiles Java directly; use scripts/verify-java.sh"
            )


def check_quality_wiring(root, workflows, errors):
    quality_path = workflows / "quality.yml"
    if not quality_path.is_file():
        errors.append("missing .github/workflows/quality.yml")
        return
    quality = quality_path.read_text(encoding="utf-8")
    if "scripts/architecture_check.py" not in quality:
        errors.append("architecture job does not run scripts/architecture_check.py")
    if "scripts/test_presence.py" not in quality:
        errors.append("test-presence job does not run scripts/test_presence.py")
    if "scripts/wiki_lint.py" not in quality:
        errors.append("wiki job does not run scripts/wiki_lint.py")
    wiki_root = root / "docs" / "wiki"
    if not wiki_root.is_dir():
        errors.append("missing docs/wiki directory")
    if "scripts/verify-ci-gates.sh" not in quality:
        errors.append("quality workflow does not run scripts/verify-ci-gates.sh")
    if "scripts/use_case_svgs.py" not in quality:
        errors.append("quality workflow does not run scripts/use_case_svgs.py")
    generate_at = quality.find("python3 scripts/wiki_log_index.py\n")
    check_at = quality.find("python3 scripts/wiki_log_index.py --check")
    if generate_at == -1 or check_at == -1 or generate_at > check_at:
        errors.append(
            "wiki job must generate the log index before running --check"
        )
    build_path = workflows / "build.yml"
    if build_path.is_file():
        build = build_path.read_text(encoding="utf-8")
        if "scripts/verify-release-variant.sh" not in build:
            errors.append("build job does not run scripts/verify-release-variant.sh")


def job_block(workflow, job):
    jobs_at = workflow.find("\njobs:")
    if jobs_at == -1:
        return None
    jobs = workflow[jobs_at:]
    match = re.search(rf"(?m)^  {re.escape(job)}:\s*$", jobs)
    if not match:
        return None
    rest = jobs[match.end():]
    next_job = re.search(r"(?m)^  [A-Za-z0-9_-]+:\s*$", rest)
    return rest[:next_job.start()] if next_job else rest


def job_steps(block):
    return re.split(r"(?m)^      - ", block)[1:]


def tool_pins(root, errors):
    test_path = root / "test.sh"
    format_path = root / "format.sh"
    if not test_path.is_file() or not format_path.is_file():
        errors.append("missing test.sh or format.sh for cache key check")
        return None
    test_text = test_path.read_text(encoding="utf-8")
    format_text = format_path.read_text(encoding="utf-8")
    jacoco_version = re.search(
        r"(?m)^jacoco_version=([0-9A-Za-z._-]+)\s*$", test_text
    )
    jacoco_hashes = re.findall(r"(?m)^\s*([0-9a-f]{64})\s*$", test_text)
    format_version = re.search(r"(?m)^version=([0-9A-Za-z._-]+)\s*$", format_text)
    format_hash = re.search(r"(?m)^sha256=([0-9a-f]{64})\s*$", format_text)
    if not jacoco_version or len(jacoco_hashes) != 2:
        errors.append("test.sh: could not extract JaCoCo version and 2 sha256 pins")
        return None
    if not format_version or not format_hash:
        errors.append("format.sh: could not extract google-java-format version and sha256 pin")
        return None
    return {
        "jacoco_version": jacoco_version.group(1),
        "jacoco_hashes": jacoco_hashes,
        "format_version": format_version.group(1),
        "format_hashes": [format_hash.group(1)],
    }


def check_tool_cache(workflow_name, workflow, job, tool, version, hashes, errors):
    block = job_block(workflow, job)
    if block is None:
        errors.append(f"{workflow_name}: missing job {job}")
        return
    cache_steps = [step for step in job_steps(block) if "actions/cache@" in step]
    label = f"{workflow_name} {job}: {tool} jar cache"
    if not cache_steps:
        errors.append(f"{label} step missing (actions/cache)")
        return
    reasons = []
    for step in cache_steps:
        path_match = re.search(r"(?m)^\s*path:\s*(.+?)\s*$", step)
        key_match = re.search(r"(?m)^\s*key:\s*(.+?)\s*$", step)
        cache_path = path_match.group(1).strip("\"'") if path_match else ""
        key = key_match.group(1) if key_match else ""
        if cache_path != "~/.cache/phone-router":
            reasons.append(f"path must be ~/.cache/phone-router (got {cache_path!r})")
            continue
        if version not in key or any(sha not in key for sha in hashes):
            reasons.append(
                f"key must include version {version} and sha256 {', '.join(hashes)}"
            )
            continue
        if "restore-keys" in step:
            reasons.append(
                "must not use restore-keys (a stale jar fails the checksum check)"
            )
            continue
        return
    for reason in reasons:
        errors.append(f"{label} {reason}")


def check_go_cache(workflow_name, workflow, job, errors):
    block = job_block(workflow, job)
    if block is None:
        errors.append(f"{workflow_name}: missing job {job}")
        return
    go_steps = [step for step in job_steps(block) if "actions/setup-go@" in step]
    if not go_steps:
        errors.append(f"{workflow_name} {job}: setup-go step missing")
        return
    enabled = [
        step
        for step in go_steps
        if re.search(r"(?m)^\s*cache:\s*true\s*(?:#.*)?$", step)
    ]
    if not enabled:
        errors.append(
            f"{workflow_name} {job}: setup-go must enable module/build cache with cache: true"
        )
        return
    if not any(
        re.search(
            r"(?m)^\s*cache-dependency-path:\s*agent/go\.sum\s*(?:#.*)?$", step
        )
        for step in enabled
    ):
        errors.append(
            f"{workflow_name} {job}: setup-go cache: true must set cache-dependency-path: agent/go.sum"
        )


def check_merge_queue_wiring(workflows, errors):
    for name in ("build.yml", "quality.yml", "conventional-commits.yml"):
        path = workflows / name
        if not path.is_file():
            errors.append(f"merge queue readiness: missing .github/workflows/{name}")
            continue
        text = path.read_text(encoding="utf-8")
        triggers = re.search(
            r"(?ms)^on:\s*\n(.*?)(?=^[A-Za-z0-9_-]+:\s*$)", text
        )
        if triggers is None or not re.search(
            r"(?m)^\s{2}merge_group:\s*$", triggers.group(1)
        ):
            errors.append(
                f"merge queue readiness: {name} must include merge_group trigger"
            )

    build_path = workflows / "build.yml"
    if build_path.is_file():
        verify_job = extract_job(build_path.read_text(encoding="utf-8"), "verify")
        if verify_job is not None and not re.search(
            r"(?m)^\s{4}name:\s*verify\s*\(\$\{\{\s*matrix\.shard\s*\}\}\)\s*$",
            verify_job,
        ):
            errors.append(
                "merge queue readiness: verify job must set a stable required check name: verify (${{ matrix.shard }})"
            )

    quality_path = workflows / "quality.yml"
    if quality_path.is_file():
        test_presence = extract_job(
            quality_path.read_text(encoding="utf-8"), "test-presence"
        )
        if test_presence is None:
            errors.append("merge queue readiness: quality.yml missing test-presence job")
        else:
            if not re.search(
                r"github\.event_name\s*==\s*'pull_request'\s*\|\|\s*github\.event_name\s*==\s*'merge_group'",
                test_presence,
            ):
                errors.append(
                    "merge queue readiness: test-presence must run on pull_request and merge_group"
                )
            for marker in (
                "github.event.merge_group.base_sha",
                "github.event.merge_group.head_sha",
            ):
                if marker not in test_presence:
                    errors.append(
                        f"merge queue readiness: test-presence must set {marker} for merge_group"
                    )

    commits_path = workflows / "conventional-commits.yml"
    if commits_path.is_file():
        job = extract_job(
            commits_path.read_text(encoding="utf-8"), "conventional-commits"
        )
        if job is None:
            errors.append(
                "merge queue readiness: conventional-commits.yml missing conventional-commits job"
            )
        elif not re.search(
            r'if \[ "\$EVENT_NAME" = "merge_group" \]; then[\s\S]*?exit 0',
            job,
        ):
            errors.append(
                "merge queue readiness: conventional-commits merge_group event must report success without rechecking synthesized queue commits"
            )


def check_docs_path_filter(workflows, errors):
    build_path = workflows / "build.yml"
    if not build_path.is_file():
        return
    build = build_path.read_text(encoding="utf-8")
    changes = extract_job(build, "changes")
    if changes is None:
        errors.append("docs-only path filter: missing changes job")
    else:
        if not re.search(r"dorny/paths-filter@[0-9a-f]{40}\b", changes):
            errors.append(
                "docs-only path filter: changes job must use SHA-pinned dorny/paths-filter"
            )
        if not re.search(
            r"(?m)^\s*predicate-quantifier:\s*['\"]?some-with-excludes['\"]?\s*$",
            changes,
        ):
            errors.append(
                "docs-only path filter: changes job must set predicate-quantifier: some-with-excludes"
            )
        patterns = {
            match.group(1)
            for match in re.finditer(
                r"(?m)^\s*-\s*['\"]?([^'\"\s]+)['\"]?\s*$", changes
            )
        }
        if "**" not in patterns or "!docs/**" not in patterns:
            errors.append(
                "docs-only path filter: code filter must match '**' and exclude '!docs/**'"
            )
        required_changes = (
            r"(?m)^\s*code:\s*\$\{\{\s*steps\.decision\.outputs\.code\s*\}\}\s*$",
            r"(?m)^\s*id:\s*decision\s*$",
            r"(?m)^\s*id:\s*filter\s*$",
            r"github\.event_name",
            r"steps\.filter\.outputs\.code",
            r"code=false",
            r"code=true",
        )
        for marker in required_changes:
            if not re.search(marker, changes):
                errors.append(
                    "docs-only path filter: changes job must fail closed to code=true with "
                    "decision output from the filter"
                )
                break
        if "pull_request" not in changes:
            errors.append(
                "docs-only path filter: changes job must only skip pull_request events"
            )

    heavy_checks = {
        "test": ["test.sh"],
        "build": ["scripts/verify-release-variant.sh"],
        "verify-classes": ["scripts/verify-compile-core.sh"],
        "verify": ["actions/download-artifact", "SHARD_SCRIPTS"],
    }
    gate = r"needs\.changes\.outputs\.code\s*!=\s*'false'"
    for job, markers in heavy_checks.items():
        block = extract_job(build, job)
        if block is None:
            errors.append(f"docs-only path filter: missing required job {job}")
            continue
        if job == "verify":
            needs_ok = re.search(
                r"(?m)^\s{4}needs:\s*\[changes,\s*verify-classes\]\s*$", block
            )
        else:
            needs_ok = re.search(r"(?m)^\s{4}needs:\s*changes\s*$", block)
        if not needs_ok:
            errors.append(f"docs-only path filter: {job} job must depend on changes")
        if not re.search(r"(?m)^\s{4}if:\s*\$\{\{\s*always\(\)\s*\}\}\s*$", block):
            errors.append(
                f"docs-only path filter: {job} job must gate with always() and must keep running when changes fails"
            )
        if "needs.changes.outputs.code == 'false'" not in block:
            errors.append(
                f"docs-only path filter: {job} job must report success with a skip notice"
            )
        for marker in markers:
            step = next(
                (
                    item
                    for item in job_steps(block)
                    if marker in active_lines(item)
                ),
                None,
            )
            if step is None or not re.search(
                rf"(?m)^\s*if:\s*\$\{{\{{[^}}]*{gate}[^}}]*\}}\}}\s*$",
                step,
            ):
                errors.append(
                    f"docs-only path filter: {job} job must run heavy steps when code != 'false'"
                )
                break


def check_ci_caching(root, workflows, errors):
    pins = tool_pins(root, errors)
    if pins is None:
        return
    if not (root / "agent" / "go.sum").is_file():
        errors.append("missing agent/go.sum for setup-go cache-dependency-path")
        return
    build_path = workflows / "build.yml"
    quality_path = workflows / "quality.yml"
    if build_path.is_file():
        build = build_path.read_text(encoding="utf-8")
        for job in ("test", "verify"):
            check_tool_cache(
                "build.yml",
                build,
                job,
                "JaCoCo",
                pins["jacoco_version"],
                pins["jacoco_hashes"],
                errors,
            )
        check_go_cache("build.yml", build, "verify", errors)
    else:
        errors.append("missing .github/workflows/build.yml")
    if quality_path.is_file():
        quality = quality_path.read_text(encoding="utf-8")
        check_tool_cache(
            "quality.yml",
            quality,
            "format",
            "google-java-format",
            pins["format_version"],
            pins["format_hashes"],
            errors,
        )
        check_go_cache("quality.yml", quality, "agent", errors)
    else:
        errors.append("missing .github/workflows/quality.yml")


def check_test_coverage_wiring(root, workflows, errors):
    build_path = workflows / "build.yml"
    if not build_path.is_file():
        errors.append("missing .github/workflows/build.yml")
        return
    test_job = extract_job(build_path.read_text(encoding="utf-8"), "test")
    if test_job is None:
        errors.append("missing test job in .github/workflows/build.yml")
        return
    if not re.search(
        r"(?m)^\s*run:\s*\./test\.sh\s+--coverage\s*$", active_lines(test_job)
    ):
        errors.append(
            "build.yml test job must run ./test.sh --coverage so the coverage gate stays fail-closed in CI"
        )


def check_verify_waits(root, errors):
    coverage = root / "scripts" / "verify-coverage.sh"
    if not coverage.is_file():
        errors.append("missing scripts/verify-coverage.sh")
    elif not re.search(
        r"(?m)^\s*\./test\.sh\s+--coverage\s*$",
        active_lines(coverage.read_text(encoding="utf-8")),
    ):
        errors.append("scripts/verify-coverage.sh must run ./test.sh --coverage")
    trend = root / "scripts" / "verify-coverage-trend.sh"
    if not trend.is_file():
        errors.append("missing scripts/verify-coverage-trend.sh")
    elif "./test.sh" in active_lines(trend.read_text(encoding="utf-8")):
        errors.append(
            "scripts/verify-coverage-trend.sh must not rerun ./test.sh; use a fixture report"
        )
    python_sleep = re.compile(r"\btime\.sleep\(\s*(?:[0-9]|\.)")
    for path in sorted((root / "scripts").glob("verify-*.py")):
        if python_sleep.search(path.read_text(encoding="utf-8")):
            errors.append(
                f"{path.name} uses a fixed numeric sleep; use a named poll interval in a condition wait"
            )
    java_sleep = re.compile(r"\bThread\.sleep\(\s*[0-9]")
    for path in sorted((root / "test").rglob("*Verify.java")):
        if java_sleep.search(path.read_text(encoding="utf-8")):
            errors.append(
                f"{path.relative_to(root)} uses a fixed numeric sleep; use a named poll interval in a condition wait"
            )


def main():
    root = Path(sys.argv[1]) if len(sys.argv) == 2 else ROOT
    workflows = root / ".github" / "workflows"
    if not workflows.is_dir():
        fail([f"workflow directory missing: {workflows}"])
    errors = []
    check_action_pins(workflows, errors)
    check_verify_scripts(root, errors)
    check_verify_shards(workflows, errors)
    check_shared_verify_classes(root, workflows, errors)
    check_quality_wiring(root, workflows, errors)
    check_docs_path_filter(workflows, errors)
    check_merge_queue_wiring(workflows, errors)
    check_ci_caching(root, workflows, errors)
    check_test_coverage_wiring(root, workflows, errors)
    check_verify_waits(root, errors)
    if errors:
        fail(errors)
    print(
        f"ci wiring: OK ({len(DETERMINISTIC)} deterministic verifiers in verify "
        f"shards, {len(EXCLUDED_LIVE)} live exclusions, shared verify classes)"
    )


if __name__ == "__main__":
    main()
