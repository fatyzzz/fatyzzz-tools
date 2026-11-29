#!/usr/bin/env bash
# Compiles the Bitwig-free core and runs the self-test. Prints AQ_OK on success.
set -euo pipefail
cd "$(dirname "$0")/.."
JDK="${JDK:-../.cache/jdk25/Contents/Home}"
OUT="$(mktemp -d /tmp/fatyzzz-audio-quantize-test.XXXXXX)"
trap 'rm -rf "$OUT"' EXIT
"$JDK/bin/javac" --release 21 -d "$OUT" src/io/github/fatyzzz/audioquantize/core/*.java test/AudioQuantSelfTest.java
"$JDK/bin/java" -ea -cp "$OUT" AudioQuantSelfTest
