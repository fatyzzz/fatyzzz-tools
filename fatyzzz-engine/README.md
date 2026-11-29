# Audio Editor: fatyzzz Beats+ Slice

**Experimental.** It ships a native library for Bitwig's audio engine. Built against Bitwig Studio 6.1.7; the
native part checks the engine it lands in and stays out (stock Bitwig) on any build it doesn't recognise.

| Platform | Status |
|---|---|
| macOS, Apple Silicon | ✅ tested live |
| Windows x64 | ✅ tested live (Bitwig 6.1.7, Windows 11) |
| Linux x64 | ⚠️ hooks into the engine, audio not verified |
| macOS, Intel | ⚠️ included, not tested live |

Bitwig 6.1 to 6.1.10. On any other system the mod does nothing at all: the Tail menu stays stock and nothing
native is loaded.

Adds **Beats+** as a 4th choice in the Inspector's **Tail** menu of an audio event in **Slice** mode (next to None,
Grain and Ping-pong).

## What Beats+ does
When a sliced clip plays slower than its own tempo, Bitwig leaves a gap (None) or fills it with a grain / ping-pong
of the slice end. Beats+ renders those slices the way Live's Beats mode does, with two improvements:
- the low end (below 120 Hz) runs through one continuous time-stretch, and each hit keeps its own low end
  (kick body) verbatim for up to 400 ms before handing over, so kicks keep their pitch and punch;
- the high end of each slice plays verbatim from its onset and fills the rest of the slot back and forth.

Only clips set to Beats+ use it. None, Grain and Ping-pong play exactly as stock Bitwig. Beats+ applies to slicing at
onsets (Slice at: Onsets), slowed down (25-100 % speed), without pitch or speed changes; anything else plays as
Ping-pong.

## How to pick it
Select an audio event, set Stretch mode to Slice, open Tail in the Inspector and pick **Beats+**. One undo step.
Picking None / Grain / Ping-pong again leaves Beats+.

## Without the mod
Beats+ is saved as **Tail = Ping-pong** plus **Grain size = Large** (Grain size is hidden and unused in Slice mode).
A project opens normally in Bitwig without this mod and those clips play stock Ping-pong. The same happens if the
native part is off (kill switch below) or did not install: Beats+ clips fall back to Ping-pong, never silence.

**Caveat:** the marker is that combination, so a Slice clip that already had Ping-pong and Grain size Large (left
from an earlier Stretch edit) shows up as Beats+. Leaving Beats+ resets Grain size to Normal; if you later switch a
Beats+ clip to Stretch mode it keeps Grain size Large.

## How it works
- Java side: adds the Beats+ item to the Tail menu and marks Beats+ events for the engine, but only while the native
  part reports itself live (its `status` file, see below).
- Native side: loaded into Bitwig's audio engine process when Bitwig starts it, and swaps the render of Beats+ slices
  only. Everything else goes straight to Bitwig's own render. Time-stretching uses
  [Signalsmith Stretch](https://github.com/Signalsmith-Audio/signalsmith-stretch) (MIT).
  - macOS: `libfatyzzz_engine.dylib` (arm64 + x86_64) through `DYLD_INSERT_LIBRARIES`.
  - Windows: `fatyzzz_engine.dll`, loaded into the engine right after it starts.
  - Linux: `libfatyzzz_engine.so` through `LD_PRELOAD`.
  - The library patches the engine only with a map of its layout: one of the files in `maps/`, else one it builds
    from the running engine at load (a few ms) and keeps, so the next start reuses it: `maps/` in the native files folder on macOS and Windows (see
    Troubleshooting), `~/.cache/fatyzzz-engine/maps/` (or `$XDG_CACHE_HOME/fatyzzz-engine/maps/`) on Linux. If the engine doesn't pass every check, it stays stock.
- Source: `src/` (Java) and `native/` (C++, `native/build.sh` rebuilds the Apple Silicon part of the dylib and
  ad-hoc signs it). The Windows, Linux and Intel libraries come prebuilt in the release zip.

## Troubleshooting
Native files live in one folder per system:
- macOS: `~/Library/Application Support/fatyzzz-engine/` (log: `/tmp/fatyzzz-engine.log`)
- Windows: `%APPDATA%\fatyzzz-engine\` (log: `engine.log` there)
- Linux: `~/.config/fatyzzz-engine/` or `$XDG_CONFIG_HOME/fatyzzz-engine/` (log: `engine.log` there)

- Bitwig's log has the Java side.
- Kill switch: create `disabled` in that folder or set `FATYZZZ_ENGINE_DISABLED=1`: the library loads but patches
  nothing, Beats+ clips play Ping-pong.
- Optional tuning: `params` in that folder (`key=value`, e.g. `render=0` for stock). No file = the tuned defaults.
- If the engine does not start: untick the mod in Patchbay Launcher and relaunch.
