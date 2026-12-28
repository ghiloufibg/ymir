#!/bin/sh
# Boots Linux several times and reports the median boot time and speed. Needs the fixtures and a
# finished mvn verify. Takes the number of runs, and an engine: REFERENCE, INTERPRETER or COMPILER.
set -eu
cd "$(dirname "$0")/.."
classes=$(ls -d ymir-*/target/classes ymir-tests/target/test-classes | tr '\n' ':')
exec java --enable-native-access=ALL-UNNAMED -Dymir.fixtures=fixtures -cp "$classes" \
  io.github.ghiloufibg.ymir.tests.Benchmark "${1:-5}" "${2:-COMPILER}"
