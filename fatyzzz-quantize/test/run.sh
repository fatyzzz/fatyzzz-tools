#!/usr/bin/env bash
# Compiles the Bitwig-free core and runs the self-test. Prints QUANT_OK on success.
set -euo pipefail
cd "$(dirname "$0")/.."
JDK="${JDK:-../.cache/jdk25/Contents/Home}"
OUT="$(mktemp -d /tmp/fatyzzz-quantize-test.XXXXXX)"
trap 'rm -rf "$OUT"' EXIT
"$JDK/bin/javac" --release 21 -d "$OUT" src/io/github/fatyzzz/quantize/core/QuantizeCore.java test/QuantizeSelfTest.java
"$JDK/bin/java" -ea -cp "$OUT" QuantizeSelfTest
