# Changelog

## 0.1.12

- Works inside Bitwig 6.2: WAV and AIFF files are now read by the mod itself, since Java's sound package is missing from Bitwig 6.2's own Java. On 6.1 the files decode to the same samples as before.

## 0.1.11

- Works on Bitwig 6.2 Beta 1: the mod ships a second build for it (`variants/macos-6.2-Beta-1/`), which Patchbay 0.36.0-dev.17-fz.3 or newer picks on 6.2. The build for 6.1 is unchanged.

## 0.1.10

- Fixed: a loop whose file name has a wrong BPM ("140BPM" on a loop that plays 110) got the name's tempo. A name's tempo on a loop of up to 30 s is now checked against the audio and dropped only when the loop length and the onsets clearly agree on another tempo.

## 0.1.9

- Fixed: in the clip editor the right-click actions said "nothing to do" with audio events selected: Bitwig hands over the editor's selection in another form there, now read as well.

## 0.1.8

- The actions also work from the Inspector and on a selected clip (its audio events), not only on events selected in an editor.

## 0.1.3

- New *Tempo changes: Project tempo*: the project's tempo follows a song with tempo changes (warp markers on the event, tempo automation written from them), so the audio plays unstretched on the song's own grid.
- New *Set Project Tempo from Track* in the right-click menu of audio events: writes the project tempo from the selected event in one undo step, also after a restart (the song is analysed on demand when it was never mapped).
- *Tempo changes* moved to Settings > Behavior > Audio import.
- Section tempos are whole BPM when the beats fit, so a 125 song reads 125.00, not 125.01. A real 124.6 stays.
- Ramps between sections follow one smooth tempo curve, so their beats sit closer to the grid.
- Fixed: a dropped song sometimes lost its warp markers when the event wasn't placed yet.

## 0.1.2

- Files with tempo changes get the first section's tempo when *Tempo changes* is Off, so the start lines up with the project grid.
- A tempo or warp markers that arrive after the import now go into the import's undo step, so one undo removes everything.
- Tempo maps are kept on disk (`~/Library/Caches/fatyzzz-tempo/maps`), so a song comes in with its map right away the next time.
- A file whose tempo map is still running no longer gets its tempo written twice.

## 0.1.1

- Tempo maps: files of 30 s or more get their tempo sections, jumps and ramps logged. With the new *Tempo changes: Warp markers* setting, files with several sections get warp markers so every beat lands on the grid.
- Tempo changes markers: one undo step with the import.
- Long files (over 40 s) are analysed from three short excerpts, so a 4-minute MP3 takes about 150 ms.
- A result that comes after the import's 300 ms is still applied to the imported events, in the import's undo step where possible.
- Reads the BPM from the names of the file's folders, up to three levels up.
- Stems dropped together get one tempo, taken from the tag or name most of them carry.
