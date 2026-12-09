# Changelog

## 0.1.11

- Works inside Bitwig 6.2: WAV and AIFF files are now read by the mod itself, since Java's sound package is missing from Bitwig 6.2's own Java. On 6.1 the files decode to the same samples as before.

## 0.1.10

- Works on Bitwig 6.2 Beta 1: the mod ships a second build for it (`variants/macos-6.2-Beta-1/`), which Patchbay 0.36.0-dev.17-fz.3 or newer picks on 6.2. The build for 6.1 is unchanged.

## 0.1.9

- Fixed: in the clip editor Detect Transients said "nothing to do" with audio events selected: Bitwig hands over the editor's selection in another form there, now read as well.

## 0.1.8

- New **Live** switch in the Inspector block (on by default): a parameter change writes the new onsets to the selected events right away, one undo step per change. Off: Detect Transients writes them, as before.
- **Classic** is now the default algorithm. A saved choice is kept.

## 0.1.0

- First release.
