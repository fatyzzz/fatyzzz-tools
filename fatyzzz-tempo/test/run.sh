#!/usr/bin/env bash
# Compiles the Bitwig-free core (with the fatyzzz-transients core it reuses) and runs the self-test. Prints TEMPO_OK on success.
set -euo pipefail
cd "$(dirname "$0")/.."
JDK="${JDK:-../.cache/jdk25/Contents/Home}"
OUT="$(mktemp -d /tmp/tempo-test.XXXXXX)"
trap 'rm -rf "$OUT"' EXIT
"$JDK/bin/javac" --release 21 -d "$OUT" ../fatyzzz-transients/src/io/github/fatyzzz/transients/core/*.java \
  src/io/github/fatyzzz/tempo/core/*.java test/*.java
"$JDK/bin/java" -cp "$OUT" io.github.fatyzzz.tempo.core.TempoSelfTest "$@"
