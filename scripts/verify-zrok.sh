#!/bin/sh
# Records the zrok evaluation: confirms zrok2 availability or prints the install
# and enable path when the binary is absent.
set -eu

if command -v zrok2 >/dev/null 2>&1; then
    zrok2 version
    echo "SKIP: live zrok2 share check needs an enabled zrok2 environment"
    echo "(zrok2 enable <account-token> from https://myzrok.io) and --headless"
    echo "smoke test against a local dummy service"
    exit 77
fi

echo "zrok2 binary missing; official zrok v2 docs say zrok is not supported on mobile devices"
echo "Install path (Linux/proot arm64): download zrok_*_linux_arm64.tar.gz from"
echo "https://github.com/openziti/zrok/releases, extract zrok2 into ~/bin, then"
echo "enable an environment with: zrok2 enable <account-token> (token from https://myzrok.io)"
echo "Runner is covered by fake-process tests and the binary-missing path; live share"
echo "requires the binary plus an enabled account environment"
exit 77
