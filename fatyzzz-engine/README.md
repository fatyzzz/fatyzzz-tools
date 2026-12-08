# fatyzzz Engine

The native audio-engine runtime of the fatyzzz mods. It loads a small library into Bitwig's audio engine process,
hooks what it can verify there and writes down what it hooked. It adds nothing to Bitwig's UI by itself: other mods
show what it offers.

**What it powers now:** the **F-Beats** stretch mode of **fatyzzz Stretch** (`fatyzzz-slice`). Install that mod to get
F-Beats in the Stretch mode menu. More native features will be added here.

**Experimental.** Bitwig Studio 6.1 to 6.1.10 and 6.2 Beta 1; the library checks the engine it lands in and stays out (stock Bitwig)
on any build it doesn't recognise.

| Platform | Status |
|---|---|
| macOS, Apple Silicon | ✅ tested live (Bitwig 6.1.7) |
| macOS, Intel | ⚠️ included, not run live: checked against the engine files of 6.1 to 6.1.10 and 6.2 Beta 1 |
| Windows x64 | ⚠️ included, not run live: checked against the engine files of 6.1 to 6.1.10 and 6.2 Beta 1 |
| Linux x64 | ⚠️ included, not run live: checked against the engine files of 6.1 to 6.1.10 and 6.2 Beta 1 |

"Checked against the engine files" means: for every one of those Bitwig builds the library finds the stretch worker
it replaces and passes all of its safety checks on the real engine binary, and the sound code gives the same output
as the Apple Silicon build (difference below -78 dB on the test loop). It has not been heard in a running Bitwig on
those systems yet. If something is off there, use the kill switch below and tell me.

On any other system the mod does nothing at all: nothing native is loaded.

## F-Beats (native part)
The library takes over Bitwig's hidden warp mode *Stretch HD 24 bands* (id 4) and renders F-Beats in its place. What
F-Beats is and how to use it: see fatyzzz Stretch. With this mod alone (no fatyzzz Stretch 0.1.6 or newer) the mode
is not in the menu, but clips already set to it still play F-Beats. Without this mod they play the stock hidden mode.

Beats+ (a Slice tail of versions before 0.1.5) is gone; clips saved with it play Bitwig's stock Ping-pong tail.

## How it works
- Java side: starts the engine with the library loaded. Nothing else.
- The library writes a `status` file (below): `hooked fbeats pid=N` when F-Beats is in place. fatyzzz Stretch reads it.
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
- Notifications: once per launch the mod tells you in a Bitwig notification when fatyzzz Stretch is missing (F-Beats
  clips play, but the Mode menu has no F-Beats) or when the library could not hook this Bitwig build (F-Beats is off,
  such clips play stock HD 24). Nothing is shown when all is fine or when you used the kill switch.
- Kill switch: create an empty file named `disabled` in that folder or set `FATYZZZ_ENGINE_DISABLED=1` (or
  `FATYZZZ_FBEATS_DISABLED=1`): the library loads but patches nothing, fatyzzz Stretch stops offering F-Beats and such
  clips play stock HD 24.
- If the engine does not start: untick the mod in Patchbay Launcher and relaunch.
