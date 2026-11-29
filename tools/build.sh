#!/usr/bin/env bash
# Build a Patchbay (BML) kit mod and run Patchbay's offline check against the installed Bitwig. macOS.
# Usage: tools/build.sh <mod-dir>        e.g. tools/build.sh fatyzzz-chords
# Output: <root>/out/<mod-id>/ (installable folder). Exit 0 only on PREPARE_OK.
# Environment:
#   BML         Patchbay install (default: the newest BML-*-macos in ~/Library/Application Support/PatchbayLauncher/installs)
#   BITWIG_APP  Bitwig Studio.app (default: /Applications/Bitwig Studio.app)
#   JDK         JDK 25 home (default: <root>/.cache/jdk25, downloaded on first use)
# Frameworks and fatyzzz mods this mod needs are taken from <root>/out/<id> when built there, else from $BML/mods.
# Never writes into the Patchbay install or Bitwig: the check runs from a copy of the loader.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
if [ -z "${BML:-}" ]; then
  BML="$(ls -d "$HOME/Library/Application Support/PatchbayLauncher/installs/"BML-*-macos 2>/dev/null | sort -V | tail -n 1)"
fi
[ -d "${BML:-}/mods" ] || { echo "BUILD_FAILED: no Patchbay install found, set BML=<path to BML-...-macos>" >&2; exit 1; }
BITWIG_APP="${BITWIG_APP:-/Applications/Bitwig Studio.app}"
BW_BIN="$BITWIG_APP/Contents/Java"
CACHE="$ROOT/.cache"
JDK="${JDK:-$CACHE/jdk25/Contents/Home}"

die() { echo "BUILD_FAILED: $*" >&2; exit 1; }
[ $# -eq 1 ] || die "usage: tools/build.sh <mod-src-dir>"
SRC="$(cd "$1" && pwd)"
[ -f "$SRC/mod.json" ] && [ -f "$SRC/build.json" ] && [ -d "$SRC/src" ] || die "$SRC needs mod.json, build.json and src/"
[ ! -e "$SRC/package/mod.json" ] || die "package/mod.json would replace the finished manifest"

# JDK 25: the mod kit's classes and Bitwig's jars are class version 69, javac 21 can't read them.
if [ ! -x "$JDK/bin/javac" ]; then
  echo "Fetching Temurin JDK 25 into $CACHE/jdk25 ..."
  mkdir -p "$CACHE/jdk25"
  curl -fsSL "https://api.adoptium.net/v3/binary/latest/25/ga/mac/$( [ "$(uname -m)" = arm64 ] && echo aarch64 || echo x64 )/jdk/hotspot/normal/eclipse" \
    | tar -xz -C "$CACHE/jdk25" --strip-components=1
fi

json() { python3 -c "import json,sys; d=json.load(open(sys.argv[1])); print(eval(sys.argv[2]))" "$@"; }
MOD_ID="$(json "$SRC/mod.json" 'd["mod"]["id"]')"
RELEASE="$(json "$SRC/build.json" 'd.get("release",21)')"
BW_VER="$(/usr/libexec/PlistBuddy -c 'Print CFBundleShortVersionString' "$BITWIG_APP/Contents/Info.plist")"
OUT="$ROOT/out/$MOD_ID"
WORK="$ROOT/build/$MOD_ID"
echo "== $MOD_ID from $SRC (Bitwig $BW_VER macOS)"

# 1. clean
rm -rf "$WORK" "$OUT"; mkdir -p "$WORK/classes" "$OUT"

# 2. compile jar, once per Bitwig build
COMPILE="$CACHE/bitwig-$BW_VER-macos-compile.jar"
if [ ! -f "$COMPILE" ]; then
  "$JDK/bin/java" -jar "$BML/modkit/bml-modkit.jar" compile-jar "$BW_BIN/bitwig.jar" "$COMPILE.tmp"
  mv "$COMPILE.tmp" "$COMPILE"
fi

# 3. framework jars (classpath_mods) from the BML install
DEPS=()
while IFS= read -r spec; do
  [ -n "$spec" ] || continue
  fid="${spec%@*}"; want="${spec#*@}"
  dir="$ROOT/out/$fid"; [ -f "$dir/helper.jar" ] || dir="$BML/mods/$fid"
  jar="$dir/helper.jar"
  [ -f "$jar" ] || die "framework $fid not in $ROOT/out or $BML/mods (build it first)"
  have="$(json "$dir/mod.json" 'd["mod"]["version"]')"
  [ "$want" = "$spec" ] || [ "$want" = "$have" ] || echo "note: build.json wants $fid@$want, install has $have (using $have)"
  DEPS+=("$jar")
done < <(json "$SRC/build.json" '"\n".join(d.get("classpath_mods",[]))')

# 4. compile
CP="$COMPILE:$BW_BIN/libs.jar:$BML/modkit/bml-api.jar"
for d in ${DEPS[@]+"${DEPS[@]}"}; do CP="$CP:$d"; done
find "$SRC/src" -name '*.java' > "$WORK/sources.txt"
[ -s "$WORK/sources.txt" ] || die "no Java sources in $SRC/src"
# Bitwig names in source are written in the compile jar's build (macOS $BW_VER): built_against must match it.
if grep -lE 'import (bitwig\.obf|com\.bitwig)\.' $(cat "$WORK/sources.txt") >/dev/null 2>&1; then
  echo "note: source uses Bitwig names; built_against must be $BW_VER/macos/universal ($(json "$SRC/mod.json" 'd["built_against"]'))"
fi
"$JDK/bin/javac" --release "$RELEASE" -proc:none -encoding UTF-8 -implicit:none \
  -sourcepath "$SRC/src" -cp "$CP" -d "$WORK/classes" @"$WORK/sources.txt" || die "javac"

# 5. finish (hooks.json, rewrite bitwig.obf.X -> X)
"$JDK/bin/java" -jar "$BML/modkit/bml-modkit.jar" finish "$WORK/classes" "$WORK/hooks.json" \
  "$BW_BIN/bitwig.jar" "$BW_BIN/libs.jar" ${DEPS[@]+"${DEPS[@]}"} || die "modkit finish"

# 6. helper.jar (+ non-Java files from src/)
(cd "$SRC/src" && find . -type f ! -name '*.java' -exec rsync -R {} "$WORK/classes/" \;)
"$JDK/bin/jar" --create --file "$OUT/helper.jar" -C "$WORK/classes" .

# 7. finished mod.json
python3 "$ROOT/tools/finish_manifest.py" "$SRC/mod.json" "$WORK/hooks.json" "$OUT/mod.json"

# 8. README, images, package/*, src/, build.json
if [ -f "$SRC/README.md" ]; then cp "$SRC/README.md" "$OUT/"; fi
if [ -d "$SRC/images" ]; then cp -R "$SRC/images" "$OUT/"; fi
if [ -d "$SRC/package" ]; then cp -R "$SRC/package/." "$OUT/"; fi
cp -R "$SRC/src" "$OUT/src"; cp "$SRC/build.json" "$OUT/"
find "$OUT" \( -name .DS_Store -o -name '._*' \) -delete
(cd "$OUT" && find . -type f ! -name SHA256SUMS.txt | sed 's|^\./||' | LC_ALL=C sort | xargs shasum -a 256 > SHA256SUMS.txt)
echo "BUILD_OK $OUT"

# Offline check: mod + its frameworks (requires + registration consumers, recursively)
TMP="$(mktemp -d /tmp/fatyzzz-check.XXXXXX)"
trap 'rm -rf "$TMP"' EXIT
CHECK="$TMP/check-mods"; mkdir -p "$CHECK"
cp -R "$OUT" "$CHECK/$MOD_ID"
python3 - "$OUT/mod.json" "$BML/mods" "$CHECK" "$ROOT/out" <<'PY' || die "missing framework"
import json, os, shutil, sys
def needs(m):
    d = json.load(open(m))
    return {r["id"] for r in d.get("requires", [])} | {r["consumer"] for r in d.get("registrations", []) if r.get("consumer")}
todo, seen = list(needs(sys.argv[1])), set()
while todo:
    i = todo.pop()
    if i in seen: continue
    seen.add(i)
    src = os.path.join(sys.argv[4], i)
    if not os.path.isfile(os.path.join(src, "mod.json")): src = os.path.join(sys.argv[2], i)
    if not os.path.isfile(os.path.join(src, "mod.json")): sys.exit(f"required mod {i} not in {sys.argv[4]} or {sys.argv[2]}")
    shutil.copytree(src, os.path.join(sys.argv[3], i))
    todo += needs(os.path.join(src, "mod.json"))
print("check-mods:", ", ".join(sorted(seen | {json.load(open(sys.argv[1]))["mod"]["id"]})))
PY

# Throwaway BML root: prepare-mod writes <loader-root>/mod-runtime (and state/), so never run the real one.
LR="$TMP/bml"; mkdir -p "$LR/loader" "$LR/state"
for f in "$BML/loader/"*; do [ "$(basename "$f")" = mod-runtime ] || cp -cR "$f" "$LR/loader/"; done
cp -cR "$BML/maps" "$LR/maps"
cp "$BML/BUILD-INFO.json" "$BML/RELEASE-MANIFEST.json" "$LR/" 2>/dev/null || true

set +e
env -u BML_MOD_SELECTION_ACTIVE -u BML_ENABLED_MODS_FILE -u BML_SESSION_ROOT -u BML_SESSION_ID \
  sh "$LR/loader/prepare-mod.sh" "$BW_BIN" "$CHECK" > "$WORK/prepare.log" 2>&1
rc=$?
set -e
tail -n 5 "$WORK/prepare.log"
rm -rf "$WORK/mod-runtime"; cp -R "$LR/loader/mod-runtime" "$WORK/mod-runtime" 2>/dev/null || true
if [ $rc -eq 0 ] && grep -q '^PREPARE_OK' "$WORK/prepare.log"; then
  echo "CHECK_OK $MOD_ID (log: $WORK/prepare.log, reports: $WORK/mod-runtime/)"
else
  grep -E 'PREPARE_FAILED|DEEP_VERIFY_FAIL|UNMAPPED|ERROR' "$WORK/prepare.log" | head -20 >&2 || true
  die "offline check rc=$rc, see $WORK/prepare.log"
fi
