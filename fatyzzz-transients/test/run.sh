#!/usr/bin/env bash
# Compiles the Bitwig-free core and runs the self-test. Prints TRANS_OK on success.
set -euo pipefail
cd "$(dirname "$0")/.."
JDK="${JDK:-../.cache/jdk25/Contents/Home}"
OUT="$(mktemp -d /tmp/transients-test.XXXXXX)"
trap 'rm -rf "$OUT"' EXIT
"$JDK/bin/javac" --release 21 -d "$OUT" src/io/github/fatyzzz/transients/core/*.java test/TransientSelfTest.java
# 256 MB heap: a header-sized allocation (one bogus length) must not need more
"$JDK/bin/java" ${JOPTS:--Xmx256m} -cp "$OUT" TransientSelfTest "$@"
