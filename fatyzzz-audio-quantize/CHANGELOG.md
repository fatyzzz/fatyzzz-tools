# Changelog

## 0.1.11

- Works inside Bitwig 6.2: WAV and AIFF files are now read by the mod itself, since Java's sound package is missing from Bitwig 6.2's own Java. On 6.1 the files decode to the same samples as before.

## 0.1.10

- Works on Bitwig 6.2 Beta 1: the mod ships a second build for it (`variants/macos-6.2-Beta-1/`), which Patchbay 0.36.0-dev.17-fz.3 or newer picks on 6.2. The build for 6.1 is unchanged.

## 0.1.9

- Fixed: in the clip editor the right-click actions said "nothing to do" with audio events selected: Bitwig hands over the editor's selection in another form there, now read as well.

## 0.1.5

- *Warp mode for RAW events*: Auto picks **F-Beats** for percussive material while the fatyzzz F-Beats Stretch mod is installed and running, else Slice with a Ping-pong tail. The Beats+ choice is replaced by Slice and F-Beats.

## 0.1.4

- The slice split no longer depends on a Bitwig split helper whose signature changes between builds, so the mod also loads on Bitwig 6.1 builds that have an older version of it.

## 0.1.1

- Stems always get Elastique Pro in the Auto warp mode, using the same stem rule as fatyzzz Slice.
