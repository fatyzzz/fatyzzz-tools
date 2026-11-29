#!/usr/bin/env bash
# Runs every mod's offline self-test (no Bitwig needed). JDK: JDK 25 home (default <root>/.cache/jdk25).
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
export JDK="${JDK:-$ROOT/.cache/jdk25/Contents/Home}"
python3 "$ROOT/tools/finish_manifest.py" --selftest
for t in "$ROOT"/fatyzzz-*/test/run.sh; do
  echo "== $(basename "$(dirname "$(dirname "$t")")")"
  bash "$t" | tail -n 2
done
echo "SELFTEST_ALL_OK"
