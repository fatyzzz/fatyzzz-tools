# fatyzzz tools

Native mods for Bitwig Studio, loaded by [Patchbay](https://github.com/shaboogen-dev/Mods) (BML). They change
Bitwig's own editors from the inside: better audio quantize, onset detection, tempo detection, MP3 gap trimming,
click-free slicing, a Beats-style slice tail, chord tools for the piano roll and a default track preset.

**Status: beta.** Report problems at [Issues](https://github.com/fatyzzz/fatyzzz-tools/issues).

## Install

1. Install [Patchbay Launcher](https://github.com/arius77R/patchbay-launcher).
2. In Patchbay Launcher open **Sources** and add `fatyzzz/fatyzzz-tools` (the repo is also listed under the
   `patchbay-mod` topic, so it may already be in the source list).
3. Tick the mods you want. Required frameworks and mods (for example fatyzzz Transients for Tempo and Trim) are
   installed with them. Restart Bitwig from Patchbay.

Each release also has one ZIP per mod, `<mod-id>-<version>.zip`, the same file for every OS.

## Mods

| Mod | Version | What it does |
|---|---|---|
| [Piano Roll: fatyzzz Chords](fatyzzz-chords/) | 0.1.0 | Diatonic chords on the selected notes, chord-tone selection and smooth voice leading. |
| [Piano Roll: fatyzzz Quantize](fatyzzz-quantize/) | 0.1.0 | Note quantize that keeps lengths, with strength, swing, catch window, more grids and a live preview. |
| [Audio Editor: fatyzzz Audio Quantize](fatyzzz-audio-quantize/) | 0.1.4 | Onset quantize that moves only the strong hits, phase-locked across tracks; Extract Groove from Audio. |
| [Audio Editor: fatyzzz Transients](fatyzzz-transients/) | 0.1.0 | Tunable onset detector used by onset markers, slicing and audio quantize. |
| [Audio Editor: fatyzzz Tempo](fatyzzz-tempo/) | 0.1.3 | Whole-BPM tempo detection for loops, from tags, file and folder names or onsets; tempo maps for songs with tempo changes, as warp markers or as the project's tempo (Set Project Tempo from Track). |
| [Audio Editor: fatyzzz Trim](fatyzzz-trim/) | 0.1.2 | Removes the MP3/AAC encoder gap on import; Trim Silence actions. |
| [Audio Editor: fatyzzz Slice](fatyzzz-slice/) | 0.1.4 | Click-free slice joins, a per-slice Transient Envelope, Slice to Events with Fades, and a stretch mode for new audio by sound type. |
| [Audio Editor: fatyzzz Beats+ Slice](fatyzzz-engine/) | 0.1.2 | Experimental: a Beats+ tail for slowed-down Slice mode. macOS Apple Silicon and Windows x64 tested live; Linux x64 hooks in, audio not verified; Intel Mac included, untested. |
| [Arranger: fatyzzz Default Track](fatyzzz-default-track/) | 0.1.2 | Experimental: new empty tracks get the track preset you chose, colored like their group or the track above. |
| [Interface: fatyzzz Trackpad](fatyzzz-trackpad/) | 0.1.0 | Scroll on the Mac trackpad to change knobs, faders and number fields; Option + pinch zooms vertically. macOS only. |
| [Other: fatyzzz Devtools](fatyzzz-devtools/) | 0.1.0-dev.1 | Experimental, for mod developers: lets a local script drive Bitwig for automated tests. Off by default. |

Each folder has a README with where to find the mod in Bitwig, its settings and its limits.

## Requirements

- Bitwig Studio 6.1.x with Patchbay. Built and tested on Bitwig Studio 6.1.7 for macOS.
- Windows and Linux should work through Patchbay's name maps but are untested, except Beats+ Slice (below). Trackpad is macOS only.
- Beats+ Slice ships a native library for the audio engine: tested live on macOS Apple Silicon and Windows x64;
  on Linux x64 it hooks into the engine but audio is not verified; Intel Macs are included but untested.

## Building from source

macOS, with a Patchbay install (set `BML` if it is not in the default Patchbay Launcher location; JDK 25 is
downloaded into `.cache/` on first use, or set `JDK`):

```sh
tools/build.sh fatyzzz-transients      # -> out/fatyzzz-transients/, prints BUILD_OK, PREPARE_OK, CHECK_OK
tools/package.sh fatyzzz-transients    # -> dist/fatyzzz-transients-0.1.0.zip
tools/install.sh fatyzzz-transients    # copy a build into your Patchbay install for testing
```

Build mods that others depend on first (fatyzzz-transients before tempo and trim). For Beats+ Slice run
`fatyzzz-engine/native/build.sh` before `tools/build.sh fatyzzz-engine` (it builds the Apple Silicon library; the
Windows, Linux and Intel libraries come prebuilt in the release zip). Most mods have an offline self-test in
`<mod>/test/run.sh`.

## Credits

- [Patchbay / BML](https://github.com/shaboogen-dev/Mods) and its frameworks by shaboogen, which these mods are
  built on.
- Mr. Frenkie's [ReaPack scripts for REAPER](https://github.com/mrfrenkie/ReaPack): the chord tools and the Classic
  transient detector are inspired by them and reimplemented from scratch; no code was copied.
- MK Slicer by Maxim Kokarev: the idea behind the Classic detector's two-envelope approach.
- [Signalsmith Stretch](https://github.com/Signalsmith-Audio/signalsmith-stretch) (MIT), used by Beats+ Slice.

Bitwig Studio is a trademark of Bitwig GmbH. These mods are not affiliated with or endorsed by Bitwig.

## License

[MIT](LICENSE)
