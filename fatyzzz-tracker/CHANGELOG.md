# Changelog

## 0.1.0

First release.

- A Tracker panel in Bitwig's lower panel (bottom-bar button, Commander "Show Tracker") that shows the open note clip as rows: note columns plus Vel, Dly, Pan, Tmb, Prs, Chc and Fx columns. It edits the clip's real notes; each edit is one Undo step.
- Notes typed on the computer keyboard like a piano (C-3 = MIDI 60, as in Bitwig), with Oct, Step and rows per beat (LPB); note off; scale chords on Shift+note.
- Hearing rows without starting Bitwig: Enter (row), Option+Enter (column), Shift+Enter (every track, also inside groups), Cmd+Enter (to the end of the pattern), F12 stops all.
- Sync play with Bitwig, or Free play on the tracker's own clock and tempo, with recording; Follow.
- Block select, copy / cut / paste / mix paste, transpose (scale aware), velocity interpolation, note mute, insert / remove row per column or for the whole track.
- Fx commands D V P C R A, applied once when typed (not stored in the clip).
- All tracks side by side; PageUp / PageDown and the clip strip jump between the track's arranger clips.
- MIDI file export (`~/Music/fatyzzz-tracker`, never overwrites) and import (one Undo step).
- Rows per beat, column layout and column mute/solo remembered per clip.
- Themes Bitwig / Renoise / Buzz, size 0.5-3, key remaps in `settings.properties`, shortcut actions *Step Audition*, *Step Audition All Tracks*, *Stop All Notes*.

Platforms: built against Bitwig 6.1.7 for macOS. Tested live on macOS 6.1.7 and 6.1.10 (map pack `macos-6.1.10-auto1`). Other 6.1.x versions are expected to work and Windows / Linux are experimental: they need BML's `*-auto1` map pack for that version and are not tested.

Needs: panel-management-framework 0.3.0-dev.8, piano-roll-framework 0.2.0-dev.1, action-menu-composition-framework 0.9.0-dev.4, preferences-composition-framework 1.0.0.

Known limits: hearing auditions is confirmed by log only, the listening check is still open; tracker playback (Enter, Free play) is 2-4 ms late; MIDI files leave out chance, pan, timbre, pressure and muted notes; the per-clip view settings stay on this computer, not in the project; launcher clips are edit-only (no playhead or Follow). See README, Known limits and Not there yet.
