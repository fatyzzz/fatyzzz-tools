#!/usr/bin/env bash
# Compiles the Bitwig-free core and runs the self-test. Prints SLICE_OK on success.
set -euo pipefail
cd "$(dirname "$0")/.."
JDK="${JDK:-../.cache/jdk25/Contents/Home}"
OUT="$(mktemp -d /tmp/slice-test.XXXXXX)"
trap 'rm -rf "$OUT"' EXIT
"$JDK/bin/javac" --release 21 -d "$OUT" src/io/github/fatyzzz/slice/core/*.java test/SliceSelfTest.java
"$JDK/bin/java" -ea -cp "$OUT" SliceSelfTest "$@"
