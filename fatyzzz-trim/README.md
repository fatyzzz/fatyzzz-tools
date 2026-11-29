# Audio Editor: fatyzzz Trim

Removes the MP3/AAC codec gap and leading silence at the start of newly imported audio, right on the timeline, without editing the file.

## MP3 gap, automatic

MP3 and AAC encoders put a short delay in front of the music: 1105 samples (25 ms at 44.1 kHz) for LAME MP3, 1024 for AAC. Bitwig decodes with ffmpeg, which skips it only when the file says how long the delay is. When it doesn't, or when the file is a WAV/AIFF made from an MP3 (common for downloaded loops), the loop starts late and drifts against the grid.

With the mod on, this is fixed when audio comes into the project, with nothing to click:

- **What changes.** The new audio event keeps its position and length; its content start moves past the gap, so the music starts exactly at the event start. Stretched and RAW events are both handled. The change is part of the import's own undo step.
- **When.** Only for audio newly imported or dragged in from the browser or Finder. Recording, copy and paste, duplicating and opening a project are not affected. **Events that already exist in a project, including projects you open, are never changed.**
- **Only provable gaps.**
  - MP3 without the LAME info tag: 1105 samples. AAC and M4A without gapless info: 1024 samples; Apple-encoded AAC: 2112. Files with gapless info get nothing, since Bitwig already skips the gap.
  - WAV/AIFF: the start of the file is checked for the traces an MP3 decode leaves. Only a clear match is trimmed; original WAV/AIFF files are left alone.
  - Other formats such as FLAC and OGG are left alone.
- **Never twice.** The shift is applied only at creation and only while the event still starts at the file's first sample.

Every import writes one log line, `import: <file>: ...`, with what was found and what was done or why it was left alone.

## Settings

Settings > Mods > fatyzzz Trim:

- **Remove MP3 gap automatically (new audio only)**, on by default.
- **Longest gap in WAV/AIFF files**, 80 ms.
- **Trim leading silence on import**, on by default: after the gap, the content start also moves past leading silence under -72 dBFS, keeping 2 ms before the first sound. Left alone when the sound comes within 5 ms or not within 500 ms.
- **Align to kick grid (songs, new audio only)**, off by default: for files of 30 s or more, checks for a small delay of the whole track (2 to 30 ms, for example from a double-encoded MP3 or export latency) against the kick grid and moves the start by it only when the onsets agree strongly. Off by default: it corrects only part of the delayed files and can also move some originals.
- **Show silence trim actions**, see below.

There is no menu item and no Inspector row for the gap.

## Silence trim, optional

Turn on **Show silence trim actions** to get **Trim Silence at Start** and **Trim Silence at End** at the top level of the audio event right-click menu, in the arranger and launcher, timeline and detail editor. Also in the Commander and assignable to shortcuts.

- They move only the event's edge to the first or last sound, like dragging the edge: the audio stays where it is on the timeline, so nothing goes off the grid.
- Events that start at the same position, such as stems, are trimmed together to the earliest first sound among them, so they stay aligned. **Trim each event separately** changes that.
- An edge with a fade is left alone; silence shorter than **Leave silence shorter than** (10 ms) is left alone; silent and reversed events are skipped. One undo step per action.
- Detection: **Threshold** -60 dB below the event's peak, **Margin** 2 ms, robust to DC offset and low noise.

## Limits

- MP3s from other encoders without the LAME tag are assumed to have LAME's delay.
- WAV/AIFF gaps are detected only for PCM WAV/AIFF files.

## Requires

fatyzzz-transients, action-menu-composition-framework, notifications-framework, preferences-composition-framework. The frameworks ship with Patchbay; fatyzzz-transients is installed automatically by Patchbay Launcher. Its decoder reads the samples.

Self-test: `fatyzzz-trim/test/run.sh` (offline, no Bitwig, needs JDK 25).

Build from source: `tools/build.sh fatyzzz-trim` (see the top-level README).
