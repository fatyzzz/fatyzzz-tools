# Audio Editor: fatyzzz Tempo

Replaces Bitwig's tempo detection for audio files. Bitwig picks a tempo of 60 x beats / file length for files under 40 seconds, so a 137 BPM loop with a 40 ms tail reads 136.22; longer files get a coarse scan biased towards 124 BPM. This mod decides the tempo itself and hands it to Bitwig wherever Bitwig sets it:

- **Audio event warp**: import with stretching, and Detect Event Tempo. Tags Bitwig reads itself (`.asd`, REX/Apple Loop, ACID, loop metadata) are kept.
- **File tempo**: automatic analysis of a file whose tempo is unknown, and Detect Tempo on the file.

There is no menu item of its own: Bitwig's Detect Tempo commands already go through this mod.

## How it works

For each audio file whose tempo Bitwig wants to analyse, in this order:

1. **ACID chunk.** A WAV file's ACID tempo, when it's a loop and the value is sane, is used as is.
2. **File name.** A clear BPM in the name (`137bpm`, `137 BPM`, `bpm137`) is used as is. A bare number (`loop_137_Am.wav`) is used only when the onsets agree with it.
3. **Onsets.** A tempo estimate from the onsets detected by fatyzzz Transients, cross-checked with a second estimate from the audio's repetition, so 4-, 8- or 16-bar loops vote for the right beat.
4. **Loop length.** For files up to 120 s, the file's length (with and without codec padding, trailing zeros or leading silence) is turned into candidate tempos for 4, 8, 16, 32... beats. A candidate close to the onset estimate whose grid the onsets fit best wins.
5. **Exact loop.** If the file is exactly a whole number of bars at a whole BPM and the onsets fit that grid well enough, that tempo is used, also for pads and risers with few onsets. Very slow or very fast results are doubled or halved when the onsets allow it.
6. **Snap.** Rounded to a whole BPM when within 0.3 BPM, to .5 only when that is clearly closer.
7. **Stems.** Files of the same length in the same folder analysed in one session get the same tempo, unless a file clearly fits its own tempo better.

If nothing is confident (pads, too few onsets, a decoding error), Bitwig's own result is used. When this mod gives a tempo, Bitwig's own file-name check that runs afterwards keeps it.

Every decision is one log line, for example:

`[fatyzzz-tempo] tempo guess: ours for loop.wav | ours 140.000, Bitwig 139.870, source length, confidence 0.29, onset estimate 139.964`

## Settings

Settings > Mods > fatyzzz Tempo:

| Setting | Default | What it does |
|---|---|---|
| Use fatyzzz tempo detection for audio files | on | Off gives Bitwig's detection back. |
| Tempo range from / to (BPM) | 70 / 180 | Estimates are folded into this range by halving or doubling. |
| Snap to whole BPM | on | Round to a whole BPM within 0.3 BPM. |
| Use tempo in file name | on | Step 2 above. |

## Limits

- The result is one constant tempo: where Bitwig's guess had a beat grid with tempo changes, this mod's tempo replaces it when confident.

## Requires

fatyzzz-transients, preferences-composition-framework. The framework ships with Patchbay; fatyzzz-transients is installed automatically by Patchbay Launcher. Audio is decoded with its decoder and onsets come from its detector.

Self-test: `fatyzzz-tempo/test/run.sh` (offline, no Bitwig, needs JDK 25).

Build from source: `tools/build.sh fatyzzz-tempo` (see the top-level README).
