#!/bin/sh
# Builds all test fixtures into fixtures/ using a container: riscv-tests, Spike, the architecture
# tests, the Linux boot images and Ubuntu. Pass script names to build only some of them, for example:
#   scripts/fixtures.sh build-riscv-tests.sh
set -eu
root=$(cd "$(dirname "$0")/.." && pwd)
host=$(cd "$root" && { pwd -W 2>/dev/null || pwd; })
docker build -t ymir-toolchain - < "$root/scripts/Dockerfile"
[ $# -gt 0 ] || set -- build-riscv-tests.sh build-spike.sh build-arch-tests.sh build-linux.sh build-ubuntu.sh
for script in "$@"; do
  MSYS_NO_PATHCONV=1 docker run --rm --user "$(id -u):$(id -g)" -e HOME=/tmp -v "$host:/ymir" -w /ymir \
    ymir-toolchain sh "scripts/$script"
done
