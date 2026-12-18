#!/usr/bin/env python3
"""Fail when production Java changes lack a changed *Test.java in the same package.

A production change under app/src/<package>/ requires at least one substantive
(added non-comment line) test change under test/<package>/*Test.java. Fixture
classes such as *Verify.java and unrelated test packages do not satisfy it.
"""
import argparse
import subprocess
import sys
from pathlib import Path

SOURCE_PREFIX = "app/src/"
TEST_PREFIX = "test/"


def git(repo, *args):
    result = subprocess.run(
        ["git", "-C", str(repo), *args],
        check=False,
        capture_output=True,
        text=True,
    )
    if result.returncode != 0:
        raise SystemExit(f"git {' '.join(args)} failed: {result.stderr.strip()}")
    return result.stdout


def changed_files(repo, base, head):
    output = git(
        repo,
        "diff",
        "--name-only",
        "--diff-filter=ACMR",
        f"{base}...{head}",
    )
    return [line for line in output.splitlines() if line]


def is_source(path):
    return path.startswith(SOURCE_PREFIX) and path.endswith(".java")


def is_test(path):
    return path.startswith(TEST_PREFIX) and path.endswith("Test.java")


def source_test_dir(source):
    relative = Path(source[len(SOURCE_PREFIX) :])
    return TEST_PREFIX + str(relative.parent)


def has_added_substantive_line(repo, base, head, path):
    diff = git(repo, "diff", "--unified=0", f"{base}...{head}", "--", path)
    for line in diff.splitlines():
        if not line.startswith("+") or line.startswith("+++"):
            continue
        content = line[1:].strip()
        if content and not content.startswith(("//", "/*", "*")):
            return True
    return False


def parse_args(argv):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repo", default=".", help="git repository root")
    parser.add_argument("base", help="base commit")
    parser.add_argument("head", help="head commit")
    return parser.parse_args(argv)


def main():
    args = parse_args(sys.argv[1:])
    repo = Path(args.repo)
    changed = changed_files(repo, args.base, args.head)
    sources = [path for path in changed if is_source(path)]
    if not sources:
        print("test-presence: OK (no production Java changes)")
        return
    tests = {
        path
        for path in changed
        if is_test(path) and has_added_substantive_line(repo, args.base, args.head, path)
    }
    missing = []
    for source in sources:
        test_dir = source_test_dir(source)
        if not any(path.startswith(test_dir + "/") for path in tests):
            missing.append(f"{source} (expected changed {test_dir}/*Test.java)")
    if missing:
        for entry in missing:
            print(f"FAIL: production change without paired test: {entry}", file=sys.stderr)
        print(
            "Add a substantive *Test.java change in the same package "
            "(TDD red-green) or label the PR no-test-required.",
            file=sys.stderr,
        )
        raise SystemExit(1)
    print(f"test-presence: OK ({len(sources)} source package(s) paired)")


if __name__ == "__main__":
    main()
