#!/usr/bin/env bash
# Compiles the Bitwig-free notice logic and runs the self-test. Prints ENGINE_OK on success.
set -euo pipefail
cd "$(dirname "$0")/.."
JDK="${JDK:-../.cache/jdk25/Contents/Home}"
[ -d "$JDK" ] || JDK="../../.cache/jdk25/Contents/Home"
OUT="$(mktemp -d /tmp/engine-test.XXXXXX)"
trap 'rm -rf "$OUT"' EXIT
"$JDK/bin/javac" --release 21 -d "$OUT" src/io/github/fatyzzz/engine/Notice.java test/NoticeSelfTest.java
"$JDK/bin/java" -ea -cp "$OUT" NoticeSelfTest
