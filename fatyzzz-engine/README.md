# Audio Editor: fatyzzz F-Beats Stretch

**F-Beats** is a time-stretch mode for drums and loops. Select an audio event or clip and pick **F-Beats** in the Inspector's **Mode** menu. With **fatyzzz Slice** installed, imported drum loops get it on their own.

**Experimental.** It ships a native library for Bitwig's audio engine. Bitwig Studio 6.1 to 6.1.10; the native part
checks the engine it lands in and stays out (stock Bitwig) on any build it doesn't recognise.

| Platform | Status |
|---|---|
| macOS, Apple Silicon | ✅ tested live (Bitwig 6.1.7) |
| macOS, Intel | ⚠️ included, not run live: checked against the engine files of 6.1 to 6.1.10 |
| Windows x64 | ⚠️ included, not run live: checked against the engine files of 6.1 to 6.1.10 |
| Linux x64 | ⚠️ included, not run live: checked against the engine files of 6.1 to 6.1.10 |

"Checked against the engine files" means: for every one of those Bitwig builds the library finds the stretch worker
it replaces and passes all of its safety checks on the real engine binary, and the sound code gives the same output
as the Apple Silicon build (difference below -78 dB on the test loop). It has not been heard in a running Bitwig on
those systems yet. If something is off there, use the kill switch below and tell me.

On any other system the mod does nothing at all: the menu stays stock and nothing native is loaded.

## F-Beats
The audio event's **Stretch mode** menu gets one more item, **F-Beats**, right after the granular modes. It is our
own time-stretch for drums and loops, made to keep hits intact when a clip is slowed down or sped up:

- every hit plays its attack untouched, at the right time (it follows the event's onsets, like Slice);
- the low end (below 180 Hz) is never smeared: it is one continuous signal, shortened or lengthened by whole periods
  where the splice is least audible, so kicks and bass keep their body and pitch;
- mids and highs are stretched between the hits by a phase vocoder that keeps tonal partials and fills long stretches
  with shaped noise instead of metallic ringing.

**Reverse** works: each slice is stretched forward and then played backwards, so a reversed clip sounds like the
stretched clip turned round. After a jump a reversed clip needs a moment (a few ms of silence) before the first slice.

**CPU:** about 1 to 2 % of one core per playing stereo clip on Apple M-series, spread evenly over the audio blocks.
On Windows, Linux and Intel Macs it uses a plain built-in FFT instead of Apple's Accelerate, which costs about a
quarter more on the same machine; it has not been measured on an x86-64 CPU yet.

**Range:** stretch and pitch each between 1/4x and 4x. Outside that the clip plays repitched instead of stretched.
A tempo change reaches the sound up to about two slices later.

**Without the mod:** F-Beats is saved as Bitwig's own hidden mode *Stretch HD 24 bands* (`STRETCH_SUBBANDS_24`).
A project opened without the mod, on a system the mod does not cover, or with the native part off plays that stock
mode: it sounds different, nothing breaks. With the mod on, every clip in that hidden mode is F-Beats.

The item only shows up while the native part reports the mode as taken over (`status` file says `hooked fbeats`).

## Beats+ is gone
Earlier versions added **Beats+** to the Tail menu of Slice-mode events. It is removed: F-Beats replaces it.
Beats+ was saved as Tail = Ping-pong plus Grain size = Large, so projects that used it open as before and those
clips now play Bitwig's stock **Ping-pong** tail, with or without the mod. Switch them to F-Beats by hand if you
want the new stretch.

## How it works
- Java side: adds the F-Beats item and its title to the Stretch mode menu, but only while the native part reports
  itself live (its `status` file, see below).
- Native side: loaded into Bitwig's audio engine process when Bitwig starts it.
  - macOS: `libfatyzzz_engine.dylib` (arm64 + x86_64) through `DYLD_INSERT_LIBRARIES`.
  - Windows: `fatyzzz_engine.dll`, loaded into the engine right after it starts.
  - Linux: `libfatyzzz_engine.so` through `LD_PRELOAD`.
- F-Beats replaces the render and reset of Bitwig's 24-band stretch worker (stereo and mono) and keeps all of its
  state in that worker's own memory: nothing is allocated on the audio thread. It is installed only if the engine
  looks exactly as expected: the sample reader and output writer match one of the files in `maps/` (on Apple Silicon
  a map is built and checked at load when none fits), and the worker passes the structure checks. Otherwise the mode stays stock.
- Source: `src/` (Java) and `native/` (C++, `native/build.sh` rebuilds the Apple Silicon part of the dylib and
  ad-hoc signs it). The Windows, Linux and Intel libraries come prebuilt in the release zip.

## Troubleshooting
Native files live in one folder per system:
- macOS: `~/Library/Application Support/fatyzzz-engine/` (log: `/tmp/fatyzzz-engine.log`)
- Windows: `%APPDATA%\fatyzzz-engine\` (log: `engine.log` there)
- Linux: `~/.config/fatyzzz-engine/` or `$XDG_CONFIG_HOME/fatyzzz-engine/` (log: `engine.log` there)

- Bitwig's log has the Java side.
- Kill switch: create an empty file named `disabled` in that folder or set `FATYZZZ_ENGINE_DISABLED=1` (or
  `FATYZZZ_FBEATS_DISABLED=1`): the library loads but patches nothing, the F-Beats item disappears and such clips
  play stock HD 24.
- If the engine does not start: untick the mod in Patchbay Launcher and relaunch.
