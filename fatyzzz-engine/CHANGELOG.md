# Changelog

## Unreleased

- Bitwig 6.2 Beta 1 support: engine maps for macOS (Apple Silicon and Intel), Windows x64 and Linux x64, checked against the 6.2 Beta 1 engine files (not run live yet).

## 0.1.9

- The F-Beats notices (fatyzzz Stretch missing, unsupported Bitwig version) are now lasting messages in Bitwig's notification centre (top right) instead of short popups.

## 0.1.7

- New: a Bitwig notification, once per launch, when something is off. Without fatyzzz Stretch: "F-Beats clips still play, but F-Beats is missing from the Mode menu. Install fatyzzz Stretch." When the native library could not hook (a Bitwig build or system it does not know): "this Bitwig version isn't supported yet. F-Beats is off; F-Beats clips play Bitwig's own Stretch HD 24." Nothing is shown when all is fine.
- Requires the Notifications framework.

## 0.1.6

- The mod is now *fatyzzz Engine*: only the native audio-engine runtime. The F-Beats menu item moved to *fatyzzz Stretch* (fatyzzz-slice 0.1.6); install or update it to pick F-Beats. Nothing changed in the sound.

## 0.1.5

- New: **F-Beats**, a time-stretch mode for drums and loops in the Stretch mode menu (Inspector > Mode > F-Beats). It follows the onsets, plays every hit untouched, keeps the low end clean and works on reversed clips. macOS Apple Silicon (tested live), Intel Macs, Windows x64 and Linux x64 (checked against the engine files of Bitwig 6.1 to 6.1.10, not run live).
- The mod is now called *fatyzzz F-Beats Stretch*.
- Removed: **Beats+** in the Tail menu. Projects that used it open as before and those clips play Bitwig's Ping-pong tail.
- Without the mod, F-Beats clips play Bitwig's own hidden Stretch HD 24 mode.

## 0.1.2

- On a Bitwig build without a shipped map, the engine map is now built when the engine starts and kept on disk, so the next start reuses it. macOS (Apple Silicon and Intel), Windows x64 and Linux x64.
- Apple Silicon now ships maps for Bitwig 6.1 to 6.1.10 too.

## 0.1.1

- Windows x64 and Linux x64 support, and Intel Macs. Windows is tested live; Linux and Intel Macs are not verified yet.
