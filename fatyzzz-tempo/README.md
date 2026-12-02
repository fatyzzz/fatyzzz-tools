# Audio Editor: fatyzzz Tempo

Replaces Bitwig's tempo detection for audio files. Bitwig picks a tempo of 60 x beats / file length for files under 40 seconds, so a 137 BPM loop with a 40 ms tail reads 136.22; longer files get a coarse scan biased towards 124 BPM. This mod decides the tempo itself and hands it to Bitwig wherever Bitwig sets it:

- **Audio event warp**: import with stretching, and Detect Event Tempo. Tags Bitwig reads itself (`.asd`, REX/Apple Loop, ACID, loop metadata) are kept.
- **File tempo**: automatic analysis of a file whose tempo is unknown, and Detect Tempo on the file.

Bitwig's Detect Tempo commands already go through this mod. Its one menu item is *Set Project Tempo from Track* (see Tempo changes).

## How it works

For each audio file whose tempo Bitwig wants to analyse, in this order:

1. **ACID chunk.** A WAV file's ACID tempo, when it's a loop and the value is sane, is used as is.
2. **File name.** A clear BPM in the name (`137bpm`, `137 BPM`, `bpm137`) is used as is, except on a loop of up to 30 s whose audio clearly says otherwise: its length is whole bars of another tempo, that tempo is more than 5 % away and no simple ratio (2, 3:2, 4:3, 5:4, 8:5) of the name's, the length is no whole number of bars at the name's tempo, and the onsets fit the other tempo at least as well. A `140BPM` loop that is 16 beats of 110 gets 110. A bare number (`loop_137_Am.wav`) is used only when the onsets agree with it. Then the same for the names of the file's folders, nearest first, up to three levels up (a kit's `Song 150 BPM/Stems/Bass.wav` gets 150); a folder named with a range such as `120-130 BPM` doesn't count.
3. **Onsets.** A tempo estimate from the onsets detected by fatyzzz Transients, cross-checked with a second estimate from the audio's repetition, so 4-, 8- or 16-bar loops vote for the right beat.
4. **Loop length.** For files up to 120 s, the file's length (with and without codec padding, trailing zeros or leading silence) is turned into candidate tempos for 4, 8, 16, 32... beats. A candidate close to the onset estimate whose grid the onsets fit best wins.
5. **Exact loop.** If the file is exactly a whole number of bars at a whole BPM and the onsets fit that grid well enough, that tempo is used, also for pads and risers with few onsets. Very slow or very fast results are doubled or halved when the onsets allow it.
6. **Snap.** Rounded to a whole BPM when within 0.3 BPM, to .5 only when that is clearly closer.
7. **Stems.** Files of the same length in the same folder analysed in one session get the same tempo, unless a file clearly fits its own tempo better. When several files of the same length are dropped together, Bitwig analyses a mix of them once; this mod decides that mix's tempo from the tag or name most of the files carry, else from the mix's audio.

**Long files.** Files over 40 s are analysed from three loud 12 s excerpts instead of the whole file, so a 4-minute MP3 is decided in about 150 ms.

**Late result.** When the analysis isn't ready within the import's 300 ms, the event keeps Bitwig's tempo for the moment and gets this mod's tempo when it's done, added to the import's undo step while that is still the latest one, else in one small *Detect Event Tempo* step. When the file's tempo map is still running, the tempo waits for it and is written only once. An event whose tempo or stretch you changed meanwhile, or that you deleted, is left alone.

**Tempo changes.** Files of 30 s or more also get a tempo map in the background: steady sections, jumps and ramps between them, or `variable` for live playing that wanders. A section's tempo is a whole BPM (or .5) when its beats fit that as well as the measured tempo, so a 125 song reads 125.00, not 125.01; a real 124.6 stays 124.6. A ramp between two sections is one smooth tempo curve fitted to its beats. The map is always logged, for example `tempo map: song.wav: 140.00 (0:00–1:42) → ramp → 172.00 (1:58–3:30)`. With *Tempo changes: Off* (default) a file with several sections gets one tempo on its new events: the first section's, so the track's start lines up with the project grid. The first section must last at least 20 s and 16 beats. A tempo from an ACID tag or the file name stays when it is within 3 % of the first section.

With *Tempo changes: Warp markers* a file with several sections gets warp markers on its new events, so every beat lands on the beat grid.

With *Tempo changes: Project tempo* the project follows the track instead (remixes, edits, DJ prep): the events get the same warp markers and the project's tempo automation is written from them over the event's range, so the audio plays unstretched and Bitwig's grid is the track's grid (for example 172 → ramp → 140). This happens by itself only when it is unambiguous: one song with tempo changes in the drop, no tempo automation in the project yet, the event on an arranger track with no other audio overlapping it. Otherwise the project tempo is left alone, the events get what *Off* gives, and a notification says why.

**Set Project Tempo from Track** (right-click on audio events or their clips in the arranger) does the same on demand for the selected events, whatever the setting, in one undo step. An event that still has one tempo gets the file's tempo map first (from the map cache, so it also works after a restart; a file never mapped is analysed then, with a notification while it runs). The project's tempo automation is replaced only over the event's range. On a steady event that is a flat tempo. The Commander lists the command too, but it gets no selection there, so use the right-click menu.

Either way the change is written once, in the import's undo step, also when the map is ready only after the import; only when you did something else meanwhile, or undid the import, does it get its own step (*Detect Event Tempo* or *Detect Tempo Map*). fatyzzz Trim's Align to kick grid follows the new tempo.

**Map cache.** A map takes about 2.5 s for a song, so maps are kept on disk, keyed by the file only, and are ready right away the next time the file comes in or for *Set Project Tempo from Track*, also after a restart: `~/Library/Caches/fatyzzz-tempo/maps` (Windows `%LOCALAPPDATA%\fatyzzz-tempo\maps`, Linux `$XDG_CACHE_HOME/fatyzzz-tempo/maps` or `~/.cache/fatyzzz-tempo/maps`). The oldest go past 2000 maps. Delete the folder to clear it.

If nothing is confident (pads, too few onsets, a decoding error), Bitwig's own result is used. When this mod gives a tempo, Bitwig's own file-name check that runs afterwards keeps it.

Every decision is one log line, for example:

`[fatyzzz-tempo] tempo guess: ours for loop.wav | ours 140.000, Bitwig 139.870, source length, confidence 0.29, onset estimate 139.964`

## Settings

Settings > Mods > fatyzzz Tempo, and *fatyzzz Tempo changes* in Settings > Behavior > Audio import:

| Setting | Default | What it does |
|---|---|---|
| Use fatyzzz tempo detection for audio files | on | Off gives Bitwig's detection back. |
| Tempo range from / to (BPM) | 70 / 180 | Estimates are folded into this range by halving or doubling. |
| Snap to whole BPM | on | Round to a whole BPM within 0.3 BPM. |
| Use tempo in file name | on | Step 2 above. |
| fatyzzz Tempo changes (Behavior > Audio import) | Off | Off: events of files with tempo sections get the first section's tempo. *Warp markers*: they get warp markers. *Project tempo*: warp markers, and the project's tempo follows them (see Tempo changes). The map is logged either way. |

## Limits

- The import's tempo is one constant tempo: where Bitwig's guess had a beat grid with tempo changes, this mod's tempo replaces it when confident. Files with tempo sections get the first section's tempo, or warp markers with *Tempo changes: Warp markers*.
- No tempo map for files under 30 s, no tempo changes inside a section, no time-signature changes.
- *Project tempo* writes tempo steps (one per beat along a ramp), not Bitwig's tempo curves, and never writes into existing tempo automation by itself (use *Set Project Tempo from Track*).

## Requires

fatyzzz-transients, preferences-composition-framework, action-menu-composition-framework, notifications-framework. The frameworks ship with Patchbay; fatyzzz-transients is installed automatically by Patchbay Launcher. Audio is decoded with its decoder and onsets come from its detector.

Self-test: `fatyzzz-tempo/test/run.sh` (offline, no Bitwig, needs JDK 25).

Build from source: `tools/build.sh fatyzzz-tempo` (see the top-level README).
