#!/usr/bin/env python3
"""Select JVM *Test classes for the full, --only or --affected test.sh modes."""
import fnmatch
import re
import subprocess
import sys
from pathlib import Path

PACKAGE_PATTERN = re.compile(r"(?m)^\s*package\s+([A-Za-z0-9_.]+)\s*;")
PARTIAL_SCRIPTS = ("test.sh", "scripts/verify-java.sh")


class SelectionError(ValueError):
    """Raised when a partial selection cannot be resolved fail-closed."""


def git(repo, *args):
    result = subprocess.run(
        ["git", "-C", str(repo), *args],
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        check=False,
    )
    return result.returncode, result.stdout


def discover(repo, test_root):
    if not test_root.is_dir():
        raise SelectionError(f"test root missing: {test_root}")
    found = []
    for path in sorted(test_root.rglob("*Test.java")):
        rel = path.relative_to(repo).as_posix() if path.is_relative_to(repo) else path.as_posix()
        text = path.read_text(encoding="utf-8")
        match = PACKAGE_PATTERN.search(text)
        if not match:
            raise SelectionError(f"missing package declaration in {path}")
        class_name = f"{match.group(1)}.{path.stem}"
        found.append(
            {
                "rel": rel,
                "class_name": class_name,
                "package": match.group(1),
                "simple": path.stem,
                "text": text,
            }
        )
    if not found:
        raise SelectionError(f"no *Test.java classes under {test_root}")
    return found


def matches_pattern(pattern, entry):
    pattern = pattern.strip().replace("/", ".")
    if not pattern:
        raise SelectionError("empty --only pattern")
    full = entry["class_name"]
    simple = entry["simple"]
    package = entry["package"]
    if any(char in pattern for char in "*?["):
        candidates = (full, simple, package)
        if any(fnmatch.fnmatchcase(value, pattern) for value in candidates):
            return True
        if not pattern.startswith("*"):
            return any(
                fnmatch.fnmatchcase(value, "*." + pattern) for value in candidates
            )
        return False
    if full == pattern or simple == pattern:
        return True
    if full.startswith(pattern + "."):
        return True
    if package == pattern or package.endswith("." + pattern):
        return True
    if "." not in pattern and pattern in package.split("."):
        return True
    return False


def select_only(entries, patterns):
    selected = set()
    for pattern in patterns:
        matched = {
            entry["class_name"] for entry in entries if matches_pattern(pattern, entry)
        }
        if not matched:
            raise SelectionError(f"no test classes match --only {pattern!r}")
        selected.update(matched)
    return selected


def resolve_base(repo):
    for ref in ("origin/main", "main"):
        status, _ = git(repo, "rev-parse", "--verify", "--quiet", f"{ref}^{{commit}}")
        if status == 0:
            status, output = git(repo, "merge-base", "HEAD", ref)
            if status != 0:
                raise SelectionError(f"cannot find merge-base with {ref}")
            return ref, output.decode("utf-8").strip()
    raise SelectionError("--affected requires origin/main or main as a git base")


def changed_files(repo):
    ref, base = resolve_base(repo)
    status, output = git(repo, "diff", "--name-only", "-z", base, "--")
    if status != 0:
        raise SelectionError(f"git diff against {ref} failed")
    changed = {item for item in output.decode("utf-8").split("\0") if item}
    status, output = git(repo, "ls-files", "--others", "--exclude-standard", "-z")
    if status != 0:
        raise SelectionError("git ls-files for untracked files failed")
    changed.update(item for item in output.decode("utf-8").split("\0") if item)
    if not changed:
        raise SelectionError(f"no changed files against {ref} ({base[:12]})")
    return sorted(changed)


def package_of_core(path):
    prefix = "app/src/dev/mbanucu/phonerouter/core/"
    if not path.startswith(prefix):
        return None
    parent = Path(path).parent.as_posix().replace("/", ".")
    return parent


def references(text, symbol):
    return re.search(r"\b" + re.escape(symbol) + r"\b", text) is not None


def select_affected(repo, entries):
    repo = repo.resolve()
    by_class = {entry["class_name"]: entry for entry in entries}
    by_rel = {entry["rel"]: entry for entry in entries}
    all_classes = set(by_class)
    changed = changed_files(repo)
    selected = set()
    unmapped = []

    for path in changed:
        exists = (repo / path).exists()
        if path.startswith("test/") and path.endswith(".java"):
            if path in by_rel:
                selected.add(by_rel[path]["class_name"])
                continue
            if path.endswith("TestRunner.java"):
                selected.update(all_classes)
                continue
            if not exists:
                continue
            helper = Path(path).stem
            package_dir = Path(path).parent.as_posix() + "/"
            matches = {
                entry["class_name"]
                for entry in entries
                if entry["rel"].startswith(package_dir)
                or references(entry["text"], helper)
            }
            if matches:
                selected.update(matches)
            else:
                unmapped.append(path)
        elif path.startswith("app/src/") and path.endswith(".java"):
            if path.startswith("app/src/dev/mbanucu/phonerouter/core/"):
                package = package_of_core(path)
                symbol = Path(path).stem
                matches = {
                    entry["class_name"]
                    for entry in entries
                    if entry["package"] == package or references(entry["text"], symbol)
                }
            else:
                symbol = Path(path).stem
                matches = {
                    entry["class_name"]
                    for entry in entries
                    if entry["package"] == "dev.mbanucu.phonerouter"
                    or references(entry["text"], symbol)
                }
            if matches:
                selected.update(matches)
            else:
                unmapped.append(path)
        elif path in PARTIAL_SCRIPTS or path.startswith("scripts/test_"):
            selected.update(all_classes)
        elif path.startswith(
            ("docs/", ".agents/", "agent/", "config/", "scripts/", ".github/")
        ):
            continue
        elif path.startswith(("app/", "test/")):
            unmapped.append(path)

    if unmapped:
        raise SelectionError(
            "no test classes mapped to changed file(s): " + ", ".join(sorted(unmapped))
        )
    if not selected:
        raise SelectionError(
            "no JVM tests affected by changed files: " + ", ".join(changed)
        )
    return selected


def main(argv):
    test_root = Path("test")
    repo = Path(".")
    only_patterns = []
    only_file = None
    affected = False
    index = 0
    while index < len(argv):
        arg = argv[index]
        if arg == "--test-root":
            index += 1
            if index >= len(argv):
                raise SystemExit("usage error: --test-root requires a path")
            test_root = Path(argv[index])
        elif arg == "--repo":
            index += 1
            if index >= len(argv):
                raise SystemExit("usage error: --repo requires a path")
            repo = Path(argv[index])
        elif arg == "--only":
            index += 1
            if index >= len(argv):
                raise SystemExit("usage error: --only requires a pattern")
            only_patterns.append(argv[index])
        elif arg.startswith("--only="):
            only_patterns.append(arg[len("--only=") :])
        elif arg == "--only-file":
            index += 1
            if index >= len(argv):
                raise SystemExit("usage error: --only-file requires a path")
            only_file = Path(argv[index])
        elif arg == "--affected":
            affected = True
        else:
            raise SystemExit(f"usage error: unknown selector argument {arg}")
        index += 1

    if only_file is not None:
        if not only_file.is_file():
            print(f"FAIL: missing --only file: {only_file}", file=sys.stderr)
            raise SystemExit(1)
        only_patterns.extend(
            line for line in only_file.read_text(encoding="utf-8").splitlines()
        )
    if affected and only_patterns:
        raise SystemExit("usage error: cannot combine --only and --affected")

    try:
        entries = discover(repo.resolve(), test_root.resolve())
        if only_patterns:
            selected = select_only(entries, only_patterns)
        elif affected:
            selected = select_affected(repo, entries)
        else:
            selected = {entry["class_name"] for entry in entries}
    except SelectionError as error:
        print(f"FAIL: {error}", file=sys.stderr)
        raise SystemExit(1)

    if not selected:
        print("FAIL: no test classes selected", file=sys.stderr)
        raise SystemExit(1)
    for class_name in sorted(selected):
        print(class_name)


if __name__ == "__main__":
    main(sys.argv[1:])
