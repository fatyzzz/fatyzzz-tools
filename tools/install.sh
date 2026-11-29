#!/usr/bin/env bash
# Copy a built mod (out/<mod-id>) into a Patchbay install's mods/ folder, for testing your own build.
# Usage: tools/install.sh <mod-id>
# BML: Patchbay install (default: the newest BML-*-macos in ~/Library/Application Support/PatchbayLauncher/installs).
# Normal users don't need this: install the release ZIPs with Patchbay Launcher instead.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
if [ -z "${BML:-}" ]; then
  BML="$(ls -d "$HOME/Library/Application Support/PatchbayLauncher/installs/"BML-*-macos 2>/dev/null | sort -V | tail -n 1)"
fi
[ -d "${BML:-}/mods" ] || { echo "no Patchbay install found, set BML=<path to BML-...-macos>" >&2; exit 1; }
[ $# -eq 1 ] || { echo "usage: tools/install.sh <mod-id>" >&2; exit 1; }
SRC="$ROOT/out/$1"
[ -f "$SRC/mod.json" ] && [ -f "$SRC/helper.jar" ] || { echo "no built mod at $SRC (run tools/build.sh first)" >&2; exit 1; }
DEST="$BML/mods/$1"
rm -rf "$DEST"
cp -R "$SRC" "$DEST"
echo "INSTALLED $DEST"
echo "Next: open Patchbay, tick the mod (its frameworks get ticked with it), then restart Bitwig from Patchbay."
