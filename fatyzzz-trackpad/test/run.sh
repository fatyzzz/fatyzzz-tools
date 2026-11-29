#!/usr/bin/env bash
# Compiles the Bitwig-free core and runs the self-test. Prints TRACKPAD_OK on success.
set -euo pipefail
cd "$(dirname "$0")/.."
JDK="${JDK:-../.cache/jdk25/Contents/Home}"
OUT="$(mktemp -d /tmp/fatyzzz-trackpad-test.XXXXXX)"
trap 'rm -rf "$OUT"' EXIT
"$JDK/bin/javac" --release 25 -d "$OUT" src/io/github/fatyzzz/trackpad/core/*.java test/*.java
"$JDK/bin/java" -cp "$OUT" io.github.fatyzzz.trackpad.core.TrackpadSelfTest
