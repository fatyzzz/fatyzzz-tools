# Piano Roll: fatyzzz Chords

Chord tools for Bitwig's piano roll: build diatonic chords on selected notes, select chord tones, and smooth out voice leading.

Inspired by Mr. Frenkie's ReaPack chord scripts for REAPER (https://github.com/mrfrenkie/ReaPack), reimplemented from scratch.

## Where to find it

- **Right-click on notes > Chords**: Add Chord on Each Note, Select in Each Chord, Voice Leading.
- **Note Inspector > fatyzzz Chords** block: pick a chord, a tone or a voice mode, then press the button. Shown for notes only, not when audio events or audio clips are selected.
- **Settings > Shortcuts** (categories "fatyzzz Chords: ...") and the **Commander**. A shortcut works on the note editor that has notes selected.
- **Settings > Mods > fatyzzz Chords**: options.

## Actions

| Action | What it does |
|---|---|
| Add Diatonic Triad / Seventh Chord / Ninth Chord | Every selected note becomes a root. The other chord tones are stacked by scale steps in the clip's key signature, so you get C maj in C major on C, D min on D, B dim on B. The new notes copy the root's start, length, velocity and expressions, and the whole chord stays selected. Notes that are already there aren't added twice. Without a key signature: minor or major, set in Settings. |
| Select Chord Roots / Thirds / Fifths / Sevenths / Bass Notes / Top Notes | The selection becomes that tone of every selected chord. Recognises inversions and open voicings (E2 G3 C4 is C), power chords (fifth) and sus chords (the 2nd or 4th counts as the third). Doubled tones can be selected too, set in Settings. |
| Smooth Voice Leading: free / keep top note / keep bass | Picks inversions and octaves for the whole progression at once, so voices move as little as possible, without parallel fifths and octaves, staying in the register you wrote it in. Only pitches change; timing, velocity and the number of notes stay. |

A chord is the selected notes on the same clip and MIDI channel that start together. Settings sets how close together counts as together: exact up to 1/16, default 1/32.

Each edit is one Undo step. Selecting isn't an Undo step, as in Bitwig.

## Differences from the REAPER scripts

- **Universal Third/Seventh** harmonised only the first selected note, at the edit cursor. Here every selected note gets its chord, in place, and an off-key note keeps its pitch. There is also a ninth.
- **Select Root/3rd/Fifth** missed the root of open voicings, the fifth of power chords and the third of "9 omit3". Fixed. Seventh, Bass and Top were added.
- **Chords Voicing** let single melody notes in the selection pull the voicing around. Here they're skipped. Keeping the top note or the bass is new.
- Not ported: MIDI Quantize to Grid, Transient Detector, Recent Projects and Item Properties, since Bitwig has its own equivalents.

## Requires

action-menu-composition-framework, piano-roll-framework, notifications-framework, inspector-composition-framework, preferences-composition-framework. The frameworks ship with Patchbay. Built against Bitwig 6.1.7 on macOS.

Self-test: `fatyzzz-chords/test/run.sh` (offline, no Bitwig, needs JDK 25).

Build from source: `tools/build.sh fatyzzz-chords` (see the top-level README).
