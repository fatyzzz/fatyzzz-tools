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
#
# 6.2 variant (/tmp/variants-design.md): when <mod-dir>/src-6.2/ exists, src/ is ported to macOS 6.2 Beta 1 names
# with BML's SourcePorter, src-6.2/ is copied over it, and the result is compiled and finished against the 6.2 jar
# into out/<mod-id>/variants/<build-key>/ (complete mod.json + helper.jar + package files). Static check only:
# javac against the 6.2 compile jar + `modkit finish` against the 6.2 bitwig.jar (every @Hook must resolve).
# The offline prepare check runs for the root only (installed Bitwig is 6.1).
#   PACK62      6.2 map pack zip (default ~/Projects/fatyzzz-tools/automap/results/chain-62b1/release/macos-6.2-Beta-1-auto1_map.zip)
#   BW62        dir with 6.2 Beta 1 bitwig.jar + libs.jar (default <root>/.cache/bitwig-6.2-beta1)
#   FROM_BW     dir with bitwig.jar + libs.jar of the mod's built_against build (default: installed Bitwig if the
#               same version, else <root>/.cache/bitwig-<version>-app/Contents/Java)
#   PORTER      dir with SourcePorter.java + port_manifest.py (default $BML/tools/porter, else ~/Projects/patchbay-fork/tools/porter)
# Quick compile-check of src-6.2 files (after one build.sh run has made the compile jar):
#   J=.cache/jdk25/Contents/Home/bin; K="$BML/modkit"; B=.cache/bitwig-6.2-beta1
#   $J/javac --release 21 -proc:none -d /tmp/c62 -sourcepath build/<mod-id>/v62/src \
#     -cp .cache/bitwig-6.2-Beta-1-macos-compile.jar:$B/libs.jar:$K/bml-api.jar:<framework helper.jars> <mod-dir>/src-6.2/**/*.java
#   (build/<mod-id>/v62/src is the ported+overlaid tree of the last build; or point -sourcepath at <mod-dir>/src-6.2)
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
"$JDK/bin/jar" --create --date=2026-01-01T00:00:00Z --file "$OUT/helper.jar" -C "$WORK/classes" .

# 7. finished mod.json
python3 "$ROOT/tools/finish_manifest.py" "$SRC/mod.json" "$WORK/hooks.json" "$OUT/mod.json"

# 8. README, images, package/*, src/, build.json
if [ -f "$SRC/README.md" ]; then cp "$SRC/README.md" "$OUT/"; fi
if [ -d "$SRC/images" ]; then cp -R "$SRC/images" "$OUT/"; fi
if [ -d "$SRC/package" ]; then cp -R "$SRC/package/." "$OUT/"; fi
cp -R "$SRC/src" "$OUT/src"; cp "$SRC/build.json" "$OUT/"

# 9. 6.2 variant
if [ -d "$SRC/src-6.2" ]; then
  PACK62="${PACK62:-$HOME/Projects/fatyzzz-tools/automap/results/chain-62b1/release/macos-6.2-Beta-1-auto1_map.zip}"
  BW62="${BW62:-$CACHE/bitwig-6.2-beta1}"
  if [ -z "${PORTER:-}" ]; then
    PORTER="$BML/tools/porter"; [ -f "$PORTER/SourcePorter.java" ] || PORTER="$HOME/Projects/patchbay-fork/tools/porter"
  fi
  [ -f "$PORTER/SourcePorter.java" ] && [ -f "$PORTER/port_manifest.py" ] || die "no SourcePorter in $PORTER, set PORTER"
  [ -f "$PACK62" ] || die "no 6.2 map pack $PACK62, set PACK62"
  [ -f "$BW62/bitwig.jar" ] && [ -f "$BW62/libs.jar" ] || die "no 6.2 bitwig.jar/libs.jar in $BW62, set BW62"
  PACK_DIR="$CACHE/maps/$(basename "$PACK62" .zip)"
  if [ ! -f "$PACK_DIR/map.json" ]; then
    rm -rf "$PACK_DIR" "$PACK_DIR.tmp"; mkdir -p "$PACK_DIR.tmp"
    unzip -q "$PACK62" -d "$PACK_DIR.tmp"
    mv "$(dirname "$(find "$PACK_DIR.tmp" -name map.json | head -n 1)")" "$PACK_DIR"; rm -rf "$PACK_DIR.tmp"
  fi
  KEY="$(json "$PACK_DIR/map.json" 'd["target_build_key"]')"
  TO_VER="$(python3 -c 'import json,sys; print(next(b["bitwig_version"] for b in json.load(open(sys.argv[1]))["builds"] if b["build_key"]==sys.argv[2]))' "$PACK_DIR/builds.json" "$KEY")"
  FROM_KEY="$(json "$SRC/mod.json" 'd["built_against"]["platform"]+"-"+d["built_against"]["bitwig_version"]')"
  FROM_VER="${FROM_KEY#*-}"
  REMAP="$PACK_DIR/remap/${FROM_KEY}__$KEY.tsv.gz"
  [ -f "$REMAP" ] || die "pack has no remap $FROM_KEY -> $KEY"
  if [ -z "${FROM_BW:-}" ]; then
    if [ "$FROM_VER" = "$BW_VER" ]; then FROM_BW="$BW_BIN"; else FROM_BW="$CACHE/bitwig-$FROM_VER-app/Contents/Java"; fi
  fi
  [ -f "$FROM_BW/bitwig.jar" ] || die "no $FROM_KEY bitwig.jar in $FROM_BW (needed to port src/), set FROM_BW"
  VW="$WORK/v62"; VOUT="$OUT/variants/$KEY"
  rm -rf "$VW"; mkdir -p "$VW/classes" "$VOUT"
  echo "== variant $KEY: port src/ ($FROM_KEY) + src-6.2/"

  # compile jars for the source's build and for 6.2, cached like the root's
  for pair in "$FROM_VER:$FROM_BW/bitwig.jar" "$TO_VER:$BW62/bitwig.jar"; do
    cj="$CACHE/bitwig-${pair%%:*}-macos-compile.jar"
    if [ ! -f "$cj" ]; then
      "$JDK/bin/java" -jar "$BML/modkit/bml-modkit.jar" compile-jar "${pair#*:}" "$cj.tmp"; mv "$cj.tmp" "$cj"
    fi
  done
  FROM_CP="$CACHE/bitwig-$FROM_VER-macos-compile.jar:$FROM_BW/libs.jar:$BML/modkit/bml-api.jar"
  CP62="$CACHE/bitwig-$TO_VER-macos-compile.jar:$BW62/libs.jar:$BML/modkit/bml-api.jar"
  # Framework helper jars go on the classpath as they are: javac can't use an API that names a Bitwig class
  # (those stay in the unnamed package, the compile jar has them under bitwig.obf), so their names don't leak in.
  for d in ${DEPS[@]+"${DEPS[@]}"}; do FROM_CP="$FROM_CP:$d"; CP62="$CP62:$d"; done

  # port; exit 2 = review items, printed for the author (a file replaced by src-6.2/ can ignore them)
  set +e
  "$JDK/bin/java" "$PORTER/SourcePorter.java" --cp "$FROM_CP" --map "$REMAP" --src "$SRC/src" --out "$VW/src" > "$VW/port.log" 2>&1
  prc=$?
  set -e
  grep -v '^map:' "$VW/port.log" || true
  [ $prc -eq 0 ] || [ $prc -eq 2 ] || die "SourcePorter rc=$prc, see $VW/port.log"
  (cd "$SRC/src" && find . -type f ! -name '*.java' -exec rsync -R {} "$VW/src/" \;)
  cp -R "$SRC/src-6.2/." "$VW/src/"
  find "$VW/src" \( -name .DS_Store -o -name '._*' \) -delete

  find "$VW/src" -name '*.java' | LC_ALL=C sort > "$VW/sources.txt"
  "$JDK/bin/javac" --release "$RELEASE" -proc:none -encoding UTF-8 -implicit:none \
    -sourcepath "$VW/src" -cp "$CP62" -d "$VW/classes" @"$VW/sources.txt" || die "javac (variant $KEY)"
  # static check: every @Hook / opened member must exist in the 6.2 jar
  "$JDK/bin/java" -jar "$BML/modkit/bml-modkit.jar" finish "$VW/classes" "$VW/hooks.json" \
    "$BW62/bitwig.jar" "$BW62/libs.jar" ${DEPS[@]+"${DEPS[@]}"} || die "modkit finish (variant $KEY)"
  (cd "$VW/src" && find . -type f ! -name '*.java' -exec rsync -R {} "$VW/classes/" \;)
  "$JDK/bin/jar" --create --date=2026-01-01T00:00:00Z --file "$VOUT/helper.jar" -C "$VW/classes" .

  # mod.json: the root's without generated parts, built_against ported, mod-6.2.json overrides, then finished
  python3 - "$SRC/mod.json" "$VW/mod.src.json" <<'PY'
import json, sys
m = json.load(open(sys.argv[1]))
for k in ("targets", "hooks", "helper", "fields", "opens"): m.pop(k, None)
json.dump(m, open(sys.argv[2], "w"), indent=2)
PY
  python3 "$PORTER/port_manifest.py" "$VW/mod.src.json" "$REMAP" "$TO_VER" --out "$VW/mod.ported.json" >/dev/null || die "port_manifest"
  if [ -f "$SRC/mod-6.2.json" ]; then
    python3 -c 'import json,sys; m=json.load(open(sys.argv[1])); m.update(json.load(open(sys.argv[2]))); json.dump(m,open(sys.argv[1],"w"),indent=2)' "$VW/mod.ported.json" "$SRC/mod-6.2.json"
  fi
  python3 "$ROOT/tools/finish_manifest.py" "$VW/mod.ported.json" "$VW/hooks.json" "$VOUT/mod.json"
  python3 - "$OUT/mod.json" "$VOUT/mod.json" "$KEY" <<'PY' || die "variant manifest"
import json, sys
r, v = (json.load(open(p))["mod"] for p in sys.argv[1:3])
assert (r["id"], r["version"]) == (v["id"], v["version"]), "variant mod.id/version differ from the root"
PY
  if [ -f "$SRC/README.md" ]; then cp "$SRC/README.md" "$VOUT/"; fi
  if [ -d "$SRC/package" ]; then cp -R "$SRC/package/." "$VOUT/"; fi
  cp -R "$SRC/src-6.2" "$VOUT/src-6.2"

  # Frameworks this variant requires must be translatable to 6.2 by the pack (or ship their own 6.2 variant).
  python3 - "$VOUT/mod.json" "$ROOT/out" "$BML/mods" "$PACK_DIR/remap" "$KEY" "$PORTER/port_manifest.py" "$VW" <<'PY'
import json, os, subprocess, sys
mj, outs, mods, remaps, key, pm, tmp = sys.argv[1:]
for r in json.load(open(mj)).get("requires", []):
    i = r["id"]
    d = next((p for p in (os.path.join(outs, i), os.path.join(mods, i)) if os.path.isfile(os.path.join(p, "mod.json"))), None)
    if not d: print(f"VARIANT_NOTE {i}: not found"); continue
    if os.path.isdir(os.path.join(d, "variants", key)): print(f"variant: {i} has its own {key} variant"); continue
    ba = json.load(open(os.path.join(d, "mod.json")))["built_against"]
    rm = os.path.join(remaps, f'{ba["platform"]}-{ba["bitwig_version"]}__{key}.tsv.gz')
    if not os.path.isfile(rm): print(f"VARIANT_NOTE {i}: no remap {os.path.basename(rm)} in the pack"); continue
    p = subprocess.run([sys.executable, pm, os.path.join(d, "mod.json"), rm, "x", "--out", os.path.join(tmp, f"fw-{i}.json")], capture_output=True, text=True)
    print(f"variant: {i} translates to {key}" if p.returncode == 0 else
          "".join(f"VARIANT_NOTE {i}: {l.replace('PORT_PROBLEM ', '')}\n" for l in p.stderr.splitlines()).rstrip())
PY
  # the launcher reads <id>/variants/<key>/mod.json from the repo to show the mod as available on that build before install
  mkdir -p "$SRC/variants/$KEY" && cp "$VOUT/mod.json" "$SRC/variants/$KEY/mod.json"
  echo "VARIANT_OK $VOUT"
fi

find "$OUT" \( -name .DS_Store -o -name '._*' \) -delete
(cd "$OUT" && find . -type f ! -name SHA256SUMS.txt | sed 's|^\./||' | LC_ALL=C sort | xargs shasum -a 256 > SHA256SUMS.txt)
echo "BUILD_OK $OUT"

# Offline check: mod + its frameworks (requires + registration consumers, recursively)
TMP="$(mktemp -d /tmp/fatyzzz-check.XXXXXX)"
trap 'rm -rf "$TMP"' EXIT
CHECK="$TMP/check-mods"; mkdir -p "$CHECK"
cp -R "$OUT" "$CHECK/$MOD_ID"; rm -rf "$CHECK/$MOD_ID/variants"  # the 6.1 check is for the root build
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
