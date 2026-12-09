# Changelog

## 0.1.11

- Works inside Bitwig 6.2: WAV and AIFF files are now read by the mod itself, since Java's sound package is missing from Bitwig 6.2's own Java. On 6.1 the files decode to the same samples as before.

## 0.1.10

- Works on Bitwig 6.2 Beta 1: the mod ships a second build for it (`variants/macos-6.2-Beta-1/`), which Patchbay 0.36.0-dev.17-fz.3 or newer picks on 6.2. The build for 6.1 is unchanged.

## 0.1.9

- Fixed: in the clip editor the right-click actions said "nothing to do" with audio events selected: Bitwig hands over the editor's selection in another form there, now read as well.

## 0.1.8

- The Trim Silence actions also work from the Inspector and on a selected clip (its audio events), not only on events selected in an editor.

## 0.1.2

- Align to kick grid runs again when fatyzzz Tempo changes the event's tempo after the import.
- A codec gap shift that arrives late now goes into the import's undo step.

## 0.1.1

- Align to kick grid now puts the kicks exactly on the event's beat grid, to the sample, and leaves files without a clear grid alone.
- Stems dropped together, or from a stems or construction-kit folder, get one shift for the whole group.
- Dragged files and big multi-file drops get the codec gap removed even when the check finishes late; each event is trimmed only once.
- Grid align skips files with tempo changes.
