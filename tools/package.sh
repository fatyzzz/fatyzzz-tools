#!/usr/bin/env bash
# Zip built mods for a release: out/<mod-id>/ -> dist/<mod-id>-<version>.zip with the folder <mod-id>/ at the top.
# Deterministic (sorted entries, fixed timestamps, no extra attributes). Fails when out/<mod-id>/mod.json differs
# from the repository's <mod-id>/mod.json, which Patchbay Launcher reads before downloading.
# Usage: tools/package.sh <mod-id> [...]
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
mkdir -p "$ROOT/dist"
for id in "$@"; do
  OUT="$ROOT/out/$id"
  [ -f "$OUT/mod.json" ] || { echo "PACKAGE_FAILED: no $OUT (run tools/build.sh $id)" >&2; exit 1; }
  cmp -s "$OUT/mod.json" "$ROOT/$id/mod.json" || { echo "PACKAGE_FAILED: $id/mod.json differs from the built one, copy out/$id/mod.json over it" >&2; exit 1; }
  ver="$(python3 -c 'import json,sys; m=json.load(open(sys.argv[1]))["mod"]; assert m["id"]==sys.argv[2]; print(m["version"])' "$OUT/mod.json" "$id")"
  zip="$ROOT/dist/$id-$ver.zip"
  T="$(mktemp -d)"; cp -R "$OUT" "$T/$id"
  find "$T/$id" -exec touch -h -t 202601010000 {} +
  rm -f "$zip"
  (cd "$T" && find "$id" | LC_ALL=C sort | zip -X -D -q "$zip" -@)
  rm -rf "$T"
  echo "PACKAGE_OK $zip"
done
