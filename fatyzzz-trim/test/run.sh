#!/usr/bin/env bash
# Compiles the Bitwig-free detection and plan code and runs the self-test. Prints TRIM_OK on success.
set -euo pipefail
cd "$(dirname "$0")/.."
JDK="${JDK:-../.cache/jdk25/Contents/Home}"
OUT="$(mktemp -d /tmp/trim-test.XXXXXX)"
trap 'rm -rf "$OUT"' EXIT
# fatyzzz-transients core (AudioDecoder) read from its source tree, only compiled here
"$JDK/bin/javac" --release 21 -d "$OUT" ../fatyzzz-transients/src/io/github/fatyzzz/transients/core/{AudioDecoder,Detector,Classic,PcmFile}.java \
  src/io/github/fatyzzz/trim/Trim.java src/io/github/fatyzzz/trim/GridAlign.java src/io/github/fatyzzz/trim/CodecGap.java src/io/github/fatyzzz/trim/Batch.java src/io/github/fatyzzz/trim/PcmFile.java src/io/github/fatyzzz/trim/TrimPlan.java test/TrimSelfTest.java
"$JDK/bin/java" -ea -cp "$OUT" io.github.fatyzzz.trim.TrimSelfTest "$@"
