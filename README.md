# fatyzzz tools

Native mods for Bitwig Studio, loaded by [Patchbay](https://github.com/shaboogen-dev/Mods) (BML). They change
Bitwig's own editors from the inside: better audio quantize, onset detection, tempo detection, MP3 gap trimming,
click-free slicing, the F-Beats stretch mode for drums and loops, chord tools and a tracker view for the piano roll and a default track preset.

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
| [Piano Roll: fatyzzz Tracker](fatyzzz-tracker/) | 0.2.2 | The open note clip as a tracker: rows going down, notes typed like a piano, Enter plays the row through the track's own instrument with Bitwig stopped, then steps down; Shift+Enter plays it on every track. Free and Sync playback, MIDI file export/import. macOS tested on 6.1.7 and 6.1.10. |
| [Piano Roll: fatyzzz Quantize](fatyzzz-quantize/) | 0.1.0 | Note quantize that keeps lengths, with strength, swing, catch window, more grids and a live preview. |
| [Audio Editor: fatyzzz Audio Quantize](fatyzzz-audio-quantize/) | 0.1.10 | Onset quantize that moves only the strong hits, phase-locked across tracks; Extract Groove from Audio. |
| [Audio Editor: fatyzzz Transients](fatyzzz-transients/) | 0.1.10 | Tunable onset detector used by onset markers, slicing and audio quantize. |
| [Audio Editor: fatyzzz Tempo](fatyzzz-tempo/) | 0.1.11 | Whole-BPM tempo detection for loops, from tags, file and folder names or onsets; tempo maps for songs with tempo changes, as warp markers or as the project's tempo (Set Project Tempo from Track). |
| [Audio Editor: fatyzzz Trim](fatyzzz-trim/) | 0.1.10 | Removes the MP3/AAC encoder gap on import; Trim Silence actions. |
| [Audio Editor: fatyzzz Stretch](fatyzzz-slice/) | 0.1.10 | **F-Beats**, a stretch mode for drums and loops (Inspector > Mode > F-Beats, needs fatyzzz Engine) that keeps hits and low end intact. Also click-free Slice joins, a per-slice Transient Envelope, Slice to Events with Fades, and a stretch mode for new audio by sound type. |
| [Audio Editor: fatyzzz Engine](fatyzzz-engine/) | 0.1.10 | Experimental: the native audio-engine runtime of these mods; currently it renders F-Beats for fatyzzz Stretch. macOS Apple Silicon tested live; Intel Mac, Windows x64 and Linux x64 included, checked against the engine files, not run live. |
| [Arranger: fatyzzz Default Track](fatyzzz-default-track/) | 0.1.3 | Experimental: new empty tracks get the track preset you chose, colored like their group or the track above. |
| [Interface: fatyzzz Trackpad](fatyzzz-trackpad/) | 0.1.0 | Scroll on the Mac trackpad to change knobs, faders and number fields; Option + pinch zooms vertically. macOS only. |
| [Other: fatyzzz Devtools](fatyzzz-devtools/) | 0.1.0-dev.1 | Experimental, for mod developers: lets a local script drive Bitwig for automated tests. Off by default. |

Each folder has a README with where to find the mod in Bitwig, its settings and its limits.

## Requirements

- Bitwig Studio 6.1.x with Patchbay. Built and tested on Bitwig Studio 6.1.7 for macOS.
- Bitwig Studio 6.2 Beta 1 (macOS): Audio Quantize, Transients, Tempo, Trim, Stretch and Default Track ship a second build for it in `variants/macos-6.2-Beta-1/`, picked by Patchbay 0.36.0-dev.17-fz.3 or newer with the automap 6.2 map pack; Engine has 6.2 Beta 1 maps for all four engines. Checked offline against 6.2 Beta 1, not run live.
- Windows and Linux should work through Patchbay's name maps but are untested, fatyzzz Engine included (below). Trackpad is macOS only.
- fatyzzz Engine ships a native library for the audio engine: tested live on macOS Apple Silicon. The Intel Mac,
  Windows x64 and Linux x64 libraries are checked against the engine files of Bitwig 6.1 to 6.1.10 but have not
  been run in a live Bitwig; on a build they do not recognise they leave the engine stock.

## Building from source

macOS, with a Patchbay install (set `BML` if it is not in the default Patchbay Launcher location; JDK 25 is
downloaded into `.cache/` on first use, or set `JDK`):

```sh
tools/build.sh fatyzzz-transients      # -> out/fatyzzz-transients/, prints BUILD_OK, PREPARE_OK, CHECK_OK
tools/package.sh fatyzzz-transients    # -> dist/fatyzzz-transients-0.1.0.zip
tools/install.sh fatyzzz-transients    # copy a build into your Patchbay install for testing
```

Build mods that others depend on first (fatyzzz-transients before tempo and trim, fatyzzz-engine before fatyzzz-slice). For fatyzzz Engine run
`fatyzzz-engine/native/build.sh` before `tools/build.sh fatyzzz-engine` (it builds the Apple Silicon library; the
Windows, Linux and Intel libraries come prebuilt in the release zip). Most mods have an offline self-test in
`<mod>/test/run.sh`.

## Credits

- [Patchbay / BML](https://github.com/shaboogen-dev/Mods) and its frameworks by shaboogen, which these mods are
  built on.
- Mr. Frenkie's [ReaPack scripts for REAPER](https://github.com/mrfrenkie/ReaPack): the chord tools and the Classic
  transient detector are inspired by them and reimplemented from scratch; no code was copied.
- MK Slicer by Maxim Kokarev: the idea behind the Classic detector's two-envelope approach.

Bitwig Studio is a trademark of Bitwig GmbH. These mods are not affiliated with or endorsed by Bitwig.

## License

[MIT](LICENSE)
