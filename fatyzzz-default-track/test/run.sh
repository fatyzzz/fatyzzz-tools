#!/usr/bin/env bash
# Compiles the Bitwig-free preset logic and runs the self-test. Prints DEFAULT_TRACK_OK on success.
set -euo pipefail
cd "$(dirname "$0")/.."
JDK="${JDK:-../.cache/jdk25/Contents/Home}"
OUT="$(mktemp -d /tmp/default-track-test.XXXXXX)"
trap 'rm -rf "$OUT"' EXIT
"$JDK/bin/javac" --release 21 -d "$OUT" src/io/github/fatyzzz/defaulttrack/Presets.java test/DefaultTrackSelfTest.java
"$JDK/bin/java" -ea -cp "$OUT" io.github.fatyzzz.defaulttrack.DefaultTrackSelfTest
