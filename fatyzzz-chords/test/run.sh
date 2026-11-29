#!/usr/bin/env bash
# Compiles the Bitwig-free core and runs the self-test. Prints CORE_OK and VOICE_OK on success.
set -euo pipefail
cd "$(dirname "$0")/.."
JDK="${JDK:-../.cache/jdk25/Contents/Home}"
OUT="$(mktemp -d /tmp/fatyzzz-chords-test.XXXXXX)"
trap 'rm -rf "$OUT"' EXIT
"$JDK/bin/javac" --release 21 -d "$OUT" src/io/github/fatyzzz/tools/core/*.java test/CoreSelfTest.java test/VoiceSelfTest.java
"$JDK/bin/java" -ea -cp "$OUT" CoreSelfTest
"$JDK/bin/java" -ea -cp "$OUT" VoiceSelfTest
