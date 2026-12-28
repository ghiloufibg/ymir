#!/bin/sh
. "$(dirname "$0")/common.sh"
checkout https://github.com/riscv-software-src/riscv-isa-sim "$SPIKE_COMMIT" spike
mkdir -p "$work/spike-build"
cd "$work/spike-build"
[ -f Makefile ] || ../spike/configure --prefix="$fixtures/spike" > configure.log
make -j"$jobs" > build.log 2>&1 || { tail -20 build.log; exit 1; }
make install >> build.log 2>&1
echo "Spike in $fixtures/spike/bin"
