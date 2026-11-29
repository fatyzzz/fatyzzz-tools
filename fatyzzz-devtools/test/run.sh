#!/usr/bin/env bash
# Compiles the Bitwig-free core and runs the self-test. Prints DEVTOOLS_SELFTEST_OK and DRIVE_SELFTEST_OK on success.
set -euo pipefail
cd "$(dirname "$0")/.."
JDK="${JDK:-../.cache/jdk25/Contents/Home}"
OUT="$(mktemp -d /tmp/fatyzzz-devtools-test.XXXXXX)"
trap 'rm -rf "$OUT"' EXIT
"$JDK/bin/javac" --release 21 -d "$OUT" src/io/github/fatyzzz/devtools/{Json,Channel,Check}.java test/DevtoolsSelfTest.java
"$JDK/bin/java" -ea -cp "$OUT" io.github.fatyzzz.devtools.DevtoolsSelfTest
python3 drive.py --selftest
