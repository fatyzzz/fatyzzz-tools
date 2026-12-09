# Changelog

## 0.1.11

- Works inside Bitwig 6.2: WAV and AIFF files are now read by the mod itself, since Java's sound package is missing from Bitwig 6.2's own Java. On 6.1 the files decode to the same samples as before.

## 0.1.10

- Works on Bitwig 6.2 Beta 1: the mod ships a second build for it (`variants/macos-6.2-Beta-1/`), which Patchbay 0.36.0-dev.17-fz.3 or newer picks on 6.2. The build for 6.1 is unchanged.

## 0.1.9

- Fixed: in the clip editor the right-click actions said "nothing to do" with audio events selected: Bitwig hands over the editor's selection in another form there, now read as well.
- The F-Beats project notice is now a lasting message in Bitwig's notification centre (top right) instead of a short popup.

## 0.1.8

- The Slice actions also work from the Inspector and on a selected clip (its audio events), not only on events selected in an editor.
- On events that are not in Slice mode the notification now says what to do: set the event's Mode to Slice in the Inspector first.

## 0.1.7

- New: a Bitwig notification, once per opened project, when the project has F-Beats clips while F-Beats is not running: "This project has F-Beats clips. They play as Bitwig's Stretch HD 24 until fatyzzz Engine works."

## 0.1.6

- The mod is now called *fatyzzz Stretch*. **F-Beats** lives here: the mode's item in the Stretch mode menu and its name come from this mod, shown while fatyzzz Engine reports it as running.
- Requires fatyzzz Engine 0.1.6 (the native part of F-Beats).

## 0.1.5

- *fatyzzz stretch for new audio*: every dropdown has **F-Beats**, and drum loops get it by default while the fatyzzz F-Beats Stretch mod is installed and running. Without it they get Slice as before. A dropdown you already changed keeps its choice.
- *Tail for new audio*: Beats+ is gone, drum loops get Ping-pong. A saved Beats+ setting reads as Ping-pong.

## 0.1.4

- Slice to Events with Fades no longer depends on a Bitwig split helper whose signature changes between builds, so it also loads on Bitwig 6.1 builds that have an older version of it.

## 0.1.3

- New *fatyzzz stretch for new audio* (Settings > Behavior > Defaults): new audio gets a stretch mode by sound type. Drum loops Slice, melodic loops and vocals Elastique Pro, one-shots RAW, songs and stems Elastique Pro, each changeable.
- Short vocal loops of 1 or 2 bars without a tempo in the name count as loops, not one-shots.

## 0.1.2

- A tail pick that arrives late now goes into the import's undo step.

## 0.1.1

- Stems (from stem separation, or files in stems and construction-kit folders) are kept out of the Auto tail modes.
- A late tail pick now reaches the dropped event of a drag and the events of big multi-file drops.
