# Arranger: fatyzzz Default Track

**Experimental.** It is new and has only been tested on macOS.

Every new empty audio track you add gets the track preset you chose, instead of Bitwig's blank one. Optionally the same for instrument tracks.

## Settings

Settings > Mods > fatyzzz Default Track:

- **Enabled**, on by default.
- **Audio track preset**: None, or one of the `.bwproject` files in `~/Documents/Bitwig Studio/Library/Track Presets`, subfolders included, hidden folders skipped. These are the files noctweaks Track Presets saves, but any project there works.
- **Instrument track preset**: the same, for Add Instrument Track.
- **Track color**: **Group or track above** (default) or **From preset**. See below.

The list is read when the Settings window is first built: presets saved later show up after a Bitwig restart. The choice is stored by file path, so it survives presets being added or removed.

## What it does

When you add a new audio track (Add Audio Track from its shortcut, the Commander, the main menu, the context menu of a track or of the empty space in the track list, the mixer or the clip launcher, the touch tool, or a controller script), the preset's top-level tracks are inserted where the empty track would have gone. It is one undo step and lands in the same place, inside a group too. The track keeps the name stored in the preset.

The preset is loaded the way noctweaks Track Presets loads one from the browser. noctweaks doesn't need to be installed.

Never touched: existing tracks, tracks in projects you open, duplicated or pasted tracks, tracks from loading a preset or template, and undo/redo.

If the chosen preset is missing, can't be loaded or has no tracks, the empty track is added as usual, the log gets a line, and a notification says so once per file per session.

### Track color

Bitwig gives a new empty track the project's next palette color, even inside a group. With **Group or track above** the preset track takes the color of the group it lands in; outside any group, the color of the track directly above it; at the very top of the project it keeps the preset's color. The color is part of the same insert and the same undo step, for every way of adding a track, controller scripts included. With **From preset** the track keeps the color saved in the preset. With no preset chosen, the mod disabled or Option held, Bitwig colors the track as usual.

### Option: Bitwig's plain track

Hold Option (Alt) while adding the track from a menu or a shortcut to get Bitwig's plain empty track: no preset, Bitwig's color. Controller scripts and file drops ignore Option. Bitwig binds Cmd+Option+T to Add Effect Track by default, so to bypass from the keyboard give Add Audio/Instrument Track an extra shortcut that includes Option, or use a menu with Option held.

### Audio files dropped into empty space

When you drop audio files below the last track, from the browser or Finder, Bitwig makes one audio track per file and names it after the file. With an audio preset chosen, the mod copies the preset's devices, from its first track, into each of these new tracks, inside the same undo step: one Cmd+Z removes the tracks with their clips and devices. The clips stay exactly as Bitwig and other mods left them, and each track keeps the file's name and Bitwig's default mixer settings; the devices come from the preset and the color follows the Track color setting (several dropped files all get the same color).

It acts only when every clip of that drop was just made from a file, so pasting or duplicating clips into empty space, drops onto an existing track, opening a project and undo/redo leave tracks alone. Drops below the tracks in the clip launcher should work the same but are not tested.

## Not covered yet

- **The new-track browser**, the popup where you pick a device for a new track. That's where noctweaks offers its presets, so it's left to it.
- A My Library folder moved away from `~/Documents/Bitwig Studio/Library`.

## Requires

notifications-framework, preferences-composition-framework. The frameworks ship with Patchbay.

Self-test: `fatyzzz-default-track/test/run.sh` (offline, no Bitwig, needs JDK 25).

Build from source: `tools/build.sh fatyzzz-default-track` (see the top-level README).
